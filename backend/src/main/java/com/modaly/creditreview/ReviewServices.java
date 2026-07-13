package com.modaly.creditreview;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

record StoredObject(String key, String fileName, String mimeType, byte[] bytes) {}

record Classification(String type, String label, int confidence, String status, Severity severity) {}

record ArtifactDownload(String fileName, String mimeType, Resource resource) {}

record ReviewAnalysisRequested(UUID reviewId) {}

record ReportGenerationRequested(UUID reviewId) {}

interface ObjectStorageService {
  StoredObject put(String reviewId, String fileName, String mimeType, byte[] bytes);
  byte[] get(String key);
  void delete(String key);
}

@Service
@ConditionalOnProperty(prefix = "modaly.storage", name = "provider", havingValue = "local", matchIfMissing = true)
class LocalObjectStorageService implements ObjectStorageService {
  private final Path root;

  LocalObjectStorageService(StorageProperties properties) throws IOException {
    this.root = Path.of(properties.localRoot()).toAbsolutePath().normalize();
    Files.createDirectories(root);
  }

  @Override
  public StoredObject put(String reviewId, String fileName, String mimeType, byte[] bytes) {
    try {
      String safeReview = sanitize(reviewId);
      String safeName = sanitize(fileName);
      String key = safeReview + "/" + UUID.randomUUID() + "-" + safeName;
      Path target = root.resolve(key).normalize();
      if (!target.startsWith(root)) throw new IllegalArgumentException("잘못된 저장 경로입니다.");
      Files.createDirectories(target.getParent());
      Files.write(target, bytes);
      return new StoredObject(key, fileName, mimeType, bytes);
    } catch (IOException error) {
      throw new IllegalStateException("파일 저장에 실패했습니다.", error);
    }
  }

  @Override
  public byte[] get(String key) {
    try {
      Path target = root.resolve(key).normalize();
      if (!target.startsWith(root)) throw new IllegalArgumentException("잘못된 저장 경로입니다.");
      return Files.readAllBytes(target);
    } catch (IOException error) {
      throw new IllegalArgumentException("파일을 찾을 수 없습니다.");
    }
  }

  @Override
  public void delete(String key) {
    try {
      Path target = root.resolve(key).normalize();
      if (target.startsWith(root)) Files.deleteIfExists(target);
    } catch (IOException ignored) {
    }
  }

  private String sanitize(String value) {
    return Normalizer.normalize(value == null ? "file" : value, Normalizer.Form.NFC)
        .replaceAll("[^\\p{L}\\p{N}._-]+", "_")
        .replaceAll("^_+|_+$", "");
  }
}

@Service
@ConditionalOnProperty(prefix = "modaly.storage", name = "provider", havingValue = "minio")
class MinioObjectStorageService implements ObjectStorageService {
  private final MinioClient client;
  private final String bucket;
  private final RetentionProperties retentionProperties;

  MinioObjectStorageService(StorageProperties properties, RetentionProperties retentionProperties) {
    this.bucket = properties.bucket();
    this.retentionProperties = retentionProperties;
    this.client = MinioClient.builder()
        .endpoint(properties.minioEndpoint())
        .credentials(properties.minioAccessKey(), properties.minioSecretKey())
        .build();
    ensureBucket();
  }

  @Override
  public StoredObject put(String reviewId, String fileName, String mimeType, byte[] bytes) {
    try {
      String key = sanitize(reviewId) + "/" + UUID.randomUUID() + "-" + sanitize(fileName);
      client.putObject(PutObjectArgs.builder()
          .bucket(bucket)
          .object(key)
          .contentType(mimeType == null || mimeType.isBlank() ? MediaType.APPLICATION_OCTET_STREAM_VALUE : mimeType)
          .userMetadata(Map.of("retention-expires-at", OffsetDateTime.now().plusDays(Math.max(1, retentionProperties.dataRetentionDays())).toString()))
          .stream(new ByteArrayInputStream(bytes), bytes.length, -1)
          .build());
      return new StoredObject(key, fileName, mimeType, bytes);
    } catch (Exception error) {
      throw new IllegalStateException("MinIO 파일 저장에 실패했습니다.", error);
    }
  }

  @Override
  public byte[] get(String key) {
    try (var input = client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build())) {
      return input.readAllBytes();
    } catch (Exception error) {
      throw new IllegalArgumentException("파일을 찾을 수 없습니다.");
    }
  }

  @Override
  public void delete(String key) {
    try {
      client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(key).build());
    } catch (Exception ignored) {
    }
  }

  private void ensureBucket() {
    try {
      boolean exists = client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
      if (!exists) client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
    } catch (Exception error) {
      throw new IllegalStateException("MinIO 버킷 초기화에 실패했습니다.", error);
    }
  }

  private String sanitize(String value) {
    return Normalizer.normalize(value == null ? "file" : value, Normalizer.Form.NFC)
        .replaceAll("[^\\p{L}\\p{N}._-]+", "_")
        .replaceAll("^_+|_+$", "");
  }
}

@Service
class PiiDetectionService {
  private final List<Pattern> patterns = List.of(
      Pattern.compile("\\d{6}-[1-4]\\d{6}"),
      Pattern.compile("\\b01[016789]-?\\d{3,4}-?\\d{4}\\b"),
      Pattern.compile("\\b(?!01[016789]-?\\d{3,4}-?\\d{4}\\b)(?!\\d{3}-\\d{2}-\\d{5}\\b)(?!\\d{4}-\\d{2}-\\d{2}\\b)\\d{2,6}-\\d{2,6}-\\d{2,8}\\b")
  );

  int count(String text) {
    if (text == null || text.isBlank()) return 0;
    int total = 0;
    for (Pattern pattern : patterns) {
      Matcher matcher = pattern.matcher(text);
      while (matcher.find()) total++;
    }
    return total;
  }

  String mask(String text) {
    if (text == null) return "";
    String masked = text;
    masked = masked.replaceAll("(\\d{6})-[1-4]\\d{6}", "$1-*******");
    masked = masked.replaceAll("(01[016789])-?(\\d{3,4})-?(\\d{4})", "$1-****-$3");
    masked = masked.replaceAll("\\b(?!01[016789]-?\\d{3,4}-?\\d{4}\\b)(?!\\d{3}-\\d{2}-\\d{5}\\b)(?!\\d{4}-\\d{2}-\\d{2}\\b)(\\d{2,6})-(\\d{2,6})-(\\d{2,8})\\b", "$1-****-****");
    return masked;
  }
}

interface OcrClient {
  String extractText(byte[] bytes, String fileName, String mimeType);
}

@Service
class ConfigurableOcrClient implements OcrClient {
  private static final Logger LOG = LoggerFactory.getLogger(ConfigurableOcrClient.class);
  private final AiProperties properties;
  private final ObjectMapper objectMapper;

  ConfigurableOcrClient(AiProperties properties, ObjectMapper objectMapper) {
    this.properties = properties;
    this.objectMapper = objectMapper;
  }

  @Override
  public String extractText(byte[] bytes, String fileName, String mimeType) {
    if ("upstage".equalsIgnoreCase(properties.ocrProvider()) && hasText(properties.upstageApiKey()) && hasText(properties.upstageOcrUrl())) {
      LOG.info("OCR provider=upstage file={} mime={} bytes={}", fileName, mimeType, bytes.length);
      return callOcrApi(properties.upstageOcrUrl(), properties.upstageApiKey(), bytes, fileName, "document", "Authorization", "Bearer ");
    }
    if ("clova".equalsIgnoreCase(properties.ocrProvider()) && hasText(properties.clovaOcrUrl()) && hasText(properties.clovaOcrSecret())) {
      LOG.info("OCR provider=clova file={} mime={} bytes={}", fileName, mimeType, bytes.length);
      return callOcrApi(properties.clovaOcrUrl(), properties.clovaOcrSecret(), bytes, fileName, "file", "X-OCR-SECRET", "");
    }
    LOG.info("OCR provider={} not configured; falling back to local extraction for file={}", properties.ocrProvider(), fileName);
    return "";
  }

  private String callOcrApi(String url, String key, byte[] bytes, String fileName, String formFieldName, String headerName, String prefix) {
    try {
      String boundary = "----modaly-" + UUID.randomUUID();
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      body.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
      body.write(("Content-Disposition: form-data; name=\"" + formFieldName + "\"; filename=\"" + fileName + "\"\r\n").getBytes(StandardCharsets.UTF_8));
      body.write("Content-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.UTF_8));
      body.write(bytes);
      body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
      HttpRequest request = HttpRequest.newBuilder(URI.create(url))
          .header(headerName, prefix + key)
          .header("Content-Type", "multipart/form-data; boundary=" + boundary)
          .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
          .build();
      HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
      LOG.info("OCR API response status={} file={}", response.statusCode(), fileName);
      if (response.statusCode() >= 200 && response.statusCode() < 300) return normalizeOcrBody(response.body());
    } catch (Exception error) {
      LOG.warn("OCR API request failed for file={}: {}", fileName, error.getMessage());
    }
    return "";
  }

  private String normalizeOcrBody(String body) {
    if (body == null || body.isBlank()) return "";
    try {
      JsonNode root = objectMapper.readTree(body);
      List<String> lines = new ArrayList<>();
      collectOcrText(root, "", lines);
      String text = String.join("\n", lines).trim();
      return text.isBlank() ? body : text;
    } catch (Exception ignored) {
      return body;
    }
  }

  private void collectOcrText(JsonNode node, String fieldName, List<String> lines) {
    if (node == null || node.isNull()) return;
    if (node.isTextual()) {
      String value = node.asText("").trim();
      String key = fieldName.toLowerCase(Locale.ROOT);
      if (!value.isBlank()
          && value.length() < 4000
          && (key.equals("text") || key.equals("content") || key.equals("value") || key.equals("ocrtext") || key.equals("infertext"))) {
        lines.add(value);
      }
      return;
    }
    if (node.isArray()) {
      for (JsonNode child : node) collectOcrText(child, fieldName, lines);
      return;
    }
    String ownText = ownOcrText(node);
    if (!ownText.isBlank()) {
      String bbox = ownBbox(node);
      lines.add((bbox.isBlank() ? "" : bbox + " ") + ownText);
      return;
    }
    node.fields().forEachRemaining(entry -> collectOcrText(entry.getValue(), entry.getKey(), lines));
  }

  private String ownOcrText(JsonNode node) {
    for (String key : List.of("text", "content", "value", "ocrText", "inferText")) {
      JsonNode value = node.path(key);
      if (value.isTextual() && !value.asText("").isBlank()) return value.asText("").trim();
    }
    return "";
  }

  private String ownBbox(JsonNode node) {
    for (String key : List.of("bbox", "boundingBox", "bounding_box", "box", "rect")) {
      String bbox = bboxFromNode(node.path(key));
      if (!bbox.isBlank()) return bbox;
    }
    for (String key : List.of("vertices", "boundingPoly", "bounding_poly")) {
      String bbox = bboxFromVertices(node.path(key));
      if (!bbox.isBlank()) return bbox;
    }
    return "";
  }

  private String bboxFromNode(JsonNode node) {
    if (node == null || node.isMissingNode() || node.isNull()) return "";
    if (node.isArray()) {
      List<Double> values = new ArrayList<>();
      for (JsonNode item : node) {
        if (item.isNumber()) values.add(item.asDouble());
        else if (item.isObject()) {
          values.add(item.path("x").asDouble(item.path("left").asDouble(0)));
          values.add(item.path("y").asDouble(item.path("top").asDouble(0)));
        }
      }
      if (values.size() >= 4) return bbox(values.get(0), values.get(1), values.get(2), values.get(3));
    }
    if (node.isObject()) {
      double x = node.path("x").asDouble(node.path("left").asDouble(node.path("x0").asDouble(0)));
      double y = node.path("y").asDouble(node.path("top").asDouble(node.path("y0").asDouble(0)));
      double width = node.path("width").asDouble(node.path("w").asDouble(Double.NaN));
      double height = node.path("height").asDouble(node.path("h").asDouble(Double.NaN));
      if (Double.isNaN(width)) width = Math.max(0, node.path("x1").asDouble(x) - x);
      if (Double.isNaN(height)) height = Math.max(0, node.path("y1").asDouble(y) - y);
      if (width > 0 && height > 0) return bbox(x, y, width, height);
    }
    return "";
  }

  private String bboxFromVertices(JsonNode node) {
    JsonNode vertices = node.isObject() ? node.path("vertices") : node;
    if (!vertices.isArray()) return "";
    double minX = Double.MAX_VALUE;
    double minY = Double.MAX_VALUE;
    double maxX = 0;
    double maxY = 0;
    int count = 0;
    for (JsonNode vertex : vertices) {
      double x = vertex.path("x").asDouble(vertex.path("left").asDouble(Double.NaN));
      double y = vertex.path("y").asDouble(vertex.path("top").asDouble(Double.NaN));
      if (Double.isNaN(x) || Double.isNaN(y)) continue;
      minX = Math.min(minX, x);
      minY = Math.min(minY, y);
      maxX = Math.max(maxX, x);
      maxY = Math.max(maxY, y);
      count++;
    }
    if (count < 2) return "";
    return bbox(minX, minY, Math.max(0, maxX - minX), Math.max(0, maxY - minY));
  }

  private String bbox(double x, double y, double width, double height) {
    return String.format(Locale.ROOT, "[p.1 x%.2f y%.2f w%.2f h%.2f]", x, y, width, height);
  }

  private boolean hasText(String value) {
    return value != null && !value.isBlank();
  }
}

interface FieldStructuringClient {
  List<ExtractedField> structure(String documentType, String rawText, String reviewPrompt);
}

@Service
class OpenAiFieldStructuringClient implements FieldStructuringClient {
  private static final Logger LOG = LoggerFactory.getLogger(OpenAiFieldStructuringClient.class);
  private final AiProperties properties;
  private final ObjectMapper objectMapper;

  OpenAiFieldStructuringClient(AiProperties properties, ObjectMapper objectMapper) {
    this.properties = properties;
    this.objectMapper = objectMapper;
  }

  @Override
  public List<ExtractedField> structure(String documentType, String rawText, String reviewPrompt) {
    if (properties.openaiApiKey() == null || properties.openaiApiKey().isBlank() || rawText == null || rawText.isBlank()) {
      LOG.info("OpenAI structuring skipped documentType={} hasKey={} hasText={}", documentType, properties.openaiApiKey() != null && !properties.openaiApiKey().isBlank(), rawText != null && !rawText.isBlank());
      return List.of();
    }
    String promptContext = reviewPrompt == null || reviewPrompt.isBlank() ? "담당자 추가 메모 없음" : reviewPrompt.trim();
    try {
      Map<String, Object> payload = Map.of(
          "model", properties.openaiModel(),
          "input", "다음 OCR 텍스트에서 " + documentType + "의 여신 사전 검토 필드를 추출하세요. "
              + "담당자 검토 메모를 필드 해석의 보조 컨텍스트로만 사용하고, 원문 OCR에 없는 값은 생성하지 마세요. "
              + "OCR 라인 앞에 [p.1 x10 y20 w30 h5] 형식의 좌표가 있으면 해당 필드의 bbox에 그대로 넣으세요. "
              + "좌표가 없는 필드는 bbox를 n/a로 두세요. "
              + "AI는 최종 판단자가 아니며, 담당자 검토를 돕는 구조화 보조 역할만 수행합니다.\n담당자 메모:\n"
              + promptContext + "\n텍스트:\n" + rawText,
          "text", Map.of("format", Map.of("type", "json_schema", "name", "modaly_fields", "strict", true, "schema", Map.of(
              "type", "object",
              "properties", Map.of("fields", Map.of("type", "array", "items", Map.of(
                  "type", "object",
                  "properties", Map.of(
                      "label", Map.of("type", "string"),
                      "value", Map.of("type", "string"),
                      "confidence", Map.of("type", "integer"),
                      "sourceText", Map.of("type", "string"),
                      "page", Map.of("type", "integer"),
                      "bbox", Map.of("type", "string")
                  ),
                  "required", List.of("label", "value", "confidence", "sourceText", "page", "bbox"),
                  "additionalProperties", false
              ))),
              "required", List.of("fields"),
              "additionalProperties", false
          )))
      );
      HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.openai.com/v1/responses"))
          .header("Authorization", "Bearer " + properties.openaiApiKey())
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
          .build();
      HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
      LOG.info("OpenAI structuring response status={} documentType={} model={}", response.statusCode(), documentType, properties.openaiModel());
      if (response.statusCode() < 200 || response.statusCode() >= 300) return List.of();
      return parseStructuredFields(response.body());
    } catch (Exception error) {
      LOG.warn("OpenAI structuring request failed documentType={} model={}: {}", documentType, properties.openaiModel(), error.getMessage());
    }
    return List.of();
  }

  private List<ExtractedField> parseStructuredFields(String body) throws IOException {
    String json = responseText(body);
    if (json.isBlank()) return List.of();
    JsonNode fields = objectMapper.readTree(json).path("fields");
    if (!fields.isArray()) return List.of();

    List<ExtractedField> extracted = new ArrayList<>();
    for (JsonNode node : fields) {
      String label = text(node, "label");
      String value = text(node, "value");
      if (label.isBlank() || value.isBlank()) continue;
      int confidence = Math.max(0, Math.min(100, node.path("confidence").asInt(70)));
      String bbox = text(node, "bbox");
      ExtractedField field = new ExtractedField(label, value, "OpenAI structured output", confidence, bbox.isBlank() ? "n/a" : bbox, confidence >= 85 ? Severity.green : Severity.yellow);
      String sourceText = text(node, "sourceText");
      if (!sourceText.isBlank()) field.sourceText = sourceText;
      if (node.path("page").canConvertToInt()) field.pageNumber = Math.max(1, node.path("page").asInt());
      extracted.add(field);
    }
    return extracted;
  }

  private String responseText(String body) throws IOException {
    JsonNode root = objectMapper.readTree(body);
    String direct = root.path("output_text").asText("");
    if (!direct.isBlank()) return direct;
    for (JsonNode output : root.path("output")) {
      for (JsonNode content : output.path("content")) {
        String text = content.path("text").asText("");
        if (!text.isBlank()) return text;
      }
    }
    return "";
  }

  private String text(JsonNode node, String field) {
    return node.path(field).asText("").trim();
  }
}

@Service
class DocumentExtractionService {
  private static final Logger LOG = LoggerFactory.getLogger(DocumentExtractionService.class);
  private final OcrClient ocrClient;
  private final FieldStructuringClient structuringClient;
  private final AiProperties properties;
  private final ObjectMapper objectMapper;
  private final NormalizationService normalization;
  private final PiiDetectionService piiDetection;

  DocumentExtractionService(OcrClient ocrClient, FieldStructuringClient structuringClient, AiProperties properties, ObjectMapper objectMapper, NormalizationService normalization, PiiDetectionService piiDetection) {
    this.ocrClient = ocrClient;
    this.structuringClient = structuringClient;
    this.properties = properties;
    this.objectMapper = objectMapper;
    this.normalization = normalization;
    this.piiDetection = piiDetection;
  }

  DocumentFile analyze(String fileName, String objectKey, String mimeType, long size, byte[] bytes) {
    return analyze(fileName, objectKey, mimeType, size, bytes, "", "");
  }

  DocumentFile analyze(String fileName, String objectKey, String mimeType, long size, byte[] bytes, String documentTypeHint, String reviewPrompt) {
    return analyzeInternal(fileName, objectKey, mimeType, size, bytes, documentTypeHint, reviewPrompt, true);
  }

  DocumentFile analyzeDeterministic(String fileName, String objectKey, String mimeType, long size, byte[] bytes, String documentTypeHint, String reviewPrompt) {
    return analyzeInternal(fileName, objectKey, mimeType, size, bytes, documentTypeHint, reviewPrompt, false);
  }

  private DocumentFile analyzeInternal(String fileName, String objectKey, String mimeType, long size, byte[] bytes, String documentTypeHint, String reviewPrompt, boolean allowAiStructuring) {
    String text = extractText(fileName, mimeType, bytes);
    int serverPiiCount = piiDetection.count(text);
    String protectedText = protectSensitiveText(text);
    Classification classification = classify(fileName, protectedText, documentTypeHint, reviewPrompt);
    DocumentFile document = new DocumentFile(classification.type(), classification.label(), fileName, objectKey, mimeType, size, classification.confidence(), classification.status(), classification.severity(), truncate(protectedText, 1600));
    document.serverPiiDetectionCount = serverPiiCount;
    document.sourceSafe = serverPiiCount == 0 && text != null && !text.isBlank();
    List<ExtractedField> aiFields = allowAiStructuring ? structuringClient.structure(classification.type(), protectedText, reviewPrompt) : List.of();
    List<ExtractedField> fields = aiFields.isEmpty() ? heuristicFields(classification, protectedText) : mergeDeterministicFields(classification, protectedText, aiFields);
    protectFields(fields);
    enhanceBboxes(fields, protectedText);
    fields.forEach(normalization::apply);
    protectFields(fields);
    fields.forEach(this::refreshReviewState);
    fields.forEach(document::addField);
    return document;
  }

  private String protectSensitiveText(String text) {
    return piiDetection.mask(text);
  }

  private void protectFields(List<ExtractedField> fields) {
    if (fields == null || fields.isEmpty()) return;
    for (ExtractedField field : fields) {
      field.value = protectSensitiveText(field.value);
      field.normalizedValue = protectSensitiveText(field.normalizedValue);
      field.editedValue = protectSensitiveText(field.editedValue);
      field.sourceText = protectSensitiveText(field.sourceText);
    }
  }

  String extractText(String fileName, String mimeType, byte[] bytes) {
    String lower = fileName.toLowerCase(Locale.ROOT);
    if (isText(lower, mimeType)) {
      return new String(bytes, StandardCharsets.UTF_8);
    }
    if (isPdf(lower, mimeType)) {
      try (PDDocument document = Loader.loadPDF(bytes)) {
        String text = new PDFTextStripper().getText(document);
        if (text != null && !text.isBlank()) return text;
      } catch (IOException ignored) {
      }
    }
    if (isPdfOrImage(lower, mimeType)) {
      String ocrText = ocrClient.extractText(bytes, fileName, mimeType);
      if (ocrText != null && !ocrText.isBlank()) return ocrText;
    }
    return "";
  }

  private boolean isText(String lowerFileName, String mimeType) {
    return lowerFileName.endsWith(".txt") || Optional.ofNullable(mimeType).orElse("").toLowerCase(Locale.ROOT).startsWith("text/");
  }

  Classification classify(String fileName, String text) {
    return classify(fileName, text, "", "");
  }

  Classification classify(String fileName, String text, String documentTypeHint, String reviewPrompt) {
    String userSelectedType = canonicalDocumentType(documentTypeHint);
    if (!userSelectedType.isBlank() && !"미분류/미지원".equals(userSelectedType)) {
      return new Classification(userSelectedType, displayLabel(userSelectedType), confidence(text, 92), "확인 필요", Severity.yellow);
    }
    Optional<Classification> aiClassification = classifyWithOpenAi(fileName, text, documentTypeHint, reviewPrompt);
    if (aiClassification.isPresent()) return aiClassification.get();
    String corpus = (fileName + " " + Optional.ofNullable(text).orElse("")).toLowerCase(Locale.ROOT);
    if (matches(corpus, "사업자등록증", "business", "license", "registration")) return new Classification("사업자등록증", "사업자등록증", confidence(text, 98), "완료", Severity.green);
    if (matches(corpus, "부가가치세", "과세표준", "vat")) return new Classification("부가가치세 과세표준증명", "부가가치세 과세표준증명", confidence(text, 94), "확인 필요", Severity.yellow);
    if (matches(corpus, "국세", "national_tax")) return new Classification("국세 납세증명서", "국세 납세증명서", confidence(text, 96), "완료", Severity.green);
    if (matches(corpus, "지방세", "local_tax")) return new Classification("지방세 납세증명서", "지방세 납세증명서", confidence(text, 96), "확인 필요", Severity.yellow);
    if (matches(corpus, "임대차", "lease", "rent")) return new Classification("임대차계약서", "임대차계약서", confidence(text, 90), "확인 필요", Severity.yellow);
    if (matches(corpus, "재무제표", "손익계산서", "재무상태표", "financial", "statement")) return new Classification("재무제표 최근 2개년", "재무제표 2개년", confidence(text, 90), "확인 필요", Severity.yellow);
    return new Classification("미분류/미지원", "미분류", 42, "미분류/미지원", Severity.yellow);
  }

  private Optional<Classification> classifyWithOpenAi(String fileName, String text, String documentTypeHint, String reviewPrompt) {
    if (properties.openaiApiKey() == null || properties.openaiApiKey().isBlank() || text == null || text.isBlank()) {
      LOG.info("OpenAI classification skipped file={} hasKey={} hasText={}", fileName, properties.openaiApiKey() != null && !properties.openaiApiKey().isBlank(), text != null && !text.isBlank());
      return Optional.empty();
    }
    String promptContext = reviewPrompt == null || reviewPrompt.isBlank() ? "담당자 추가 메모 없음" : reviewPrompt.trim();
    String hintContext = documentTypeHint == null || documentTypeHint.isBlank() ? "AI 자동 판별" : documentTypeHint.trim();
    try {
      Map<String, Object> payload = Map.of(
          "model", properties.openaiModel(),
          "input", "업로드된 여신 사전 검토 문서의 유형을 판별하세요. "
              + "반드시 다음 중 하나만 선택하세요: 사업자등록증, 부가가치세 과세표준증명, 국세 납세증명서, 지방세 납세증명서, 임대차계약서, 재무제표 최근 2개년, 미분류/미지원. "
              + "담당자 지정/힌트가 있으면 우선 참고하되 OCR 원문과 충돌하면 confidence를 낮추고 reason에 설명하세요. "
              + "담당자 검토 메모는 대출 목적, 업종, 예상 서류 맥락을 이해하기 위한 보조 컨텍스트입니다. "
              + "AI는 최종 판단자가 아니며 담당자의 문서 검토를 보조합니다.\n파일명: " + fileName
              + "\n담당자 지정/힌트: " + hintContext
              + "\n담당자 메모:\n" + promptContext
              + "\nOCR 텍스트:\n" + truncate(text, 12000),
          "text", Map.of("format", Map.of("type", "json_schema", "name", "modaly_document_classification", "strict", true, "schema", Map.of(
              "type", "object",
              "properties", Map.of(
                  "documentType", Map.of("type", "string"),
                  "label", Map.of("type", "string"),
                  "confidence", Map.of("type", "integer"),
                  "reason", Map.of("type", "string")
              ),
              "required", List.of("documentType", "label", "confidence", "reason"),
              "additionalProperties", false
          )))
      );
      HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.openai.com/v1/responses"))
          .header("Authorization", "Bearer " + properties.openaiApiKey())
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
          .build();
      HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
      LOG.info("OpenAI classification response status={} file={} model={}", response.statusCode(), fileName, properties.openaiModel());
      if (response.statusCode() < 200 || response.statusCode() >= 300) return Optional.empty();
      String json = responseText(response.body());
      if (json.isBlank()) return Optional.empty();
      JsonNode node = objectMapper.readTree(json);
      String type = canonicalDocumentType(node.path("documentType").asText(""));
      if (type.isBlank()) return Optional.empty();
      int confidence = Math.max(0, Math.min(100, node.path("confidence").asInt(70)));
      if ("미분류/미지원".equals(type)) {
        return Optional.of(new Classification(type, "미분류", Math.min(confidence, 55), "미분류/미지원", Severity.yellow));
      }
      String label = node.path("label").asText(type).trim();
      Severity severity = confidence >= 85 ? Severity.green : Severity.yellow;
      String status = confidence >= 85 ? "완료" : "확인 필요";
      return Optional.of(new Classification(type, label.isBlank() ? displayLabel(type) : label, confidence, status, severity));
    } catch (Exception error) {
      LOG.warn("OpenAI classification request failed file={} model={}: {}", fileName, properties.openaiModel(), error.getMessage());
      return Optional.empty();
    }
  }

  private String responseText(String body) throws IOException {
    JsonNode root = objectMapper.readTree(body);
    String direct = root.path("output_text").asText("");
    if (!direct.isBlank()) return direct;
    for (JsonNode output : root.path("output")) {
      for (JsonNode content : output.path("content")) {
        String text = content.path("text").asText("");
        if (!text.isBlank()) return text;
      }
    }
    return "";
  }

  private String canonicalDocumentType(String value) {
    String normalized = Optional.ofNullable(value).orElse("").replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    if (normalized.contains("사업자등록") || normalized.contains("businessregistration") || normalized.contains("businesslicense")) return "사업자등록증";
    if (normalized.contains("부가가치세") || normalized.contains("과세표준") || normalized.contains("vat")) return "부가가치세 과세표준증명";
    if (normalized.contains("국세") || normalized.contains("nationaltax")) return "국세 납세증명서";
    if (normalized.contains("지방세") || normalized.contains("localtax")) return "지방세 납세증명서";
    if (normalized.contains("임대차") || normalized.contains("lease") || normalized.contains("rent")) return "임대차계약서";
    if (normalized.contains("재무제표") || normalized.contains("손익계산") || normalized.contains("재무상태") || normalized.contains("financial")) return "재무제표 최근 2개년";
    if (normalized.contains("미분류") || normalized.contains("미지원") || normalized.contains("unknown") || normalized.contains("unsupported")) return "미분류/미지원";
    return "";
  }

  private String displayLabel(String type) {
    return "재무제표 최근 2개년".equals(type) ? "재무제표 2개년" : type;
  }

  private boolean isPdfOrImage(String lowerFileName, String mimeType) {
    return isPdf(lowerFileName, mimeType) || isImage(lowerFileName, mimeType);
  }

  private boolean isPdf(String lowerFileName, String mimeType) {
    return lowerFileName.endsWith(".pdf") || "application/pdf".equalsIgnoreCase(mimeType);
  }

  private boolean isImage(String lowerFileName, String mimeType) {
    return (mimeType != null && mimeType.toLowerCase(Locale.ROOT).startsWith("image/"))
        || lowerFileName.matches(".*\\.(png|jpe?g|webp|bmp)$");
  }

  private List<ExtractedField> mergeDeterministicFields(Classification classification, String text, List<ExtractedField> aiFields) {
    if (!isTaxCertificate(classification.type())) return aiFields;
    List<ExtractedField> merged = new ArrayList<>(aiFields);
    for (ExtractedField field : taxCertificateFields(text)) {
      if (missingField(field)) continue;
      int existingIndex = indexOfField(merged, field.label);
      if (existingIndex < 0) {
        merged.add(field);
        continue;
      }
      ExtractedField existing = merged.get(existingIndex);
      if (missingField(existing) || field.confidence >= existing.confidence || isCriticalTaxField(field.label)) {
        merged.set(existingIndex, field);
      }
    }
    return merged;
  }

  private boolean isTaxCertificate(String type) {
    return "국세 납세증명서".equals(type) || "지방세 납세증명서".equals(type);
  }

  private boolean isCriticalTaxField(String label) {
    return List.of("납세자명", "유효기간", "체납 여부", "발급일").contains(label);
  }

  private int indexOfField(List<ExtractedField> fields, String label) {
    for (int index = 0; index < fields.size(); index++) {
      if (fields.get(index).label.equals(label)) return index;
    }
    return -1;
  }

  private boolean missingField(ExtractedField field) {
    String value = field == null ? "" : field.effectiveValue();
    return value == null || value.isBlank() || "미확인".equals(value);
  }

  private void enhanceBboxes(List<ExtractedField> fields, String text) {
    List<OcrLine> lines = ocrLinesWithBbox(text);
    if (fields == null || fields.isEmpty() || lines.isEmpty()) return;
    for (ExtractedField field : fields) {
      if (field.hasUsableBbox()) continue;
      Optional<OcrLine> match = bestOcrLine(field, lines);
      match.ifPresent(line -> {
        field.applyBbox(line.bbox(), "upstage");
        if (field.sourceText == null || field.sourceText.isBlank()) field.sourceText = line.text();
      });
    }
  }

  private void refreshReviewState(ExtractedField field) {
    field.needsHumanReview = field.severity != Severity.green || !field.hasUsableBbox();
    if (field.bboxSource == null || field.bboxSource.isBlank()) field.bboxSource = field.hasUsableBbox() ? "heuristic" : "none";
  }

  private Optional<OcrLine> bestOcrLine(ExtractedField field, List<OcrLine> lines) {
    String source = matchKey(field.sourceText);
    String value = matchKey(field.effectiveValue());
    String label = matchKey(field.label);
    for (OcrLine line : lines) {
      if (!source.isBlank() && (line.key().contains(source) || source.contains(line.key()))) return Optional.of(line);
    }
    for (OcrLine line : lines) {
      if (!value.isBlank() && (line.key().contains(value) || value.contains(line.key()))) return Optional.of(line);
    }
    List<String> valueTokens = significantTokens(value);
    if (valueTokens.isEmpty()) return Optional.empty();
    return lines.stream()
        .filter(line -> tokenMatchRatio(valueTokens, line.key()) >= 0.8)
        .max(Comparator.comparingInt(line -> fuzzyOverlap(label + " " + value, line.key())));
  }

  private int fuzzyOverlap(String left, String right) {
    if (left == null || right == null || left.isBlank() || right.isBlank()) return 0;
    int score = 0;
    for (String token : left.split("\\s+")) {
      if (token.length() >= 2 && right.contains(token)) score += token.length();
    }
    return score;
  }

  private List<String> significantTokens(String value) {
    if (value == null || value.isBlank()) return List.of();
    return Arrays.stream(value.split("\\s+"))
        .map(String::trim)
        .filter(token -> token.length() >= 2)
        .distinct()
        .toList();
  }

  private double tokenMatchRatio(List<String> tokens, String lineKey) {
    if (tokens.isEmpty() || lineKey == null || lineKey.isBlank()) return 0;
    long matched = tokens.stream().filter(lineKey::contains).count();
    return matched / (double) tokens.size();
  }

  private List<OcrLine> ocrLinesWithBbox(String text) {
    if (text == null || text.isBlank()) return List.of();
    Pattern pattern = Pattern.compile("^(\\[p\\.\\d+\\s+x[^\\]]+\\])\\s*(.+)$", Pattern.CASE_INSENSITIVE);
    List<OcrLine> lines = new ArrayList<>();
    for (String line : text.lines().toList()) {
      Matcher matcher = pattern.matcher(line.trim());
      if (!matcher.find()) continue;
      String value = matcher.group(2).trim();
      if (!value.isBlank()) lines.add(new OcrLine(matcher.group(1), value, matchKey(value)));
    }
    return lines;
  }

  private String matchKey(String value) {
    return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
  }

  private record OcrLine(String bbox, String text, String key) {}

  private List<ExtractedField> heuristicFields(Classification classification, String text) {
    String lower = Optional.ofNullable(text).orElse("").toLowerCase(Locale.ROOT);
    if (lower.contains("business registration")) return englishBusinessRegistrationFields(text);
    if (lower.contains("tax payment certificate")) return englishTaxCertificateFields(text);
    if (lower.contains("lease contract")) return englishLeaseFields(text);
    if (lower.contains("financial statement")) return englishFinancialFields(text);
    return switch (classification.type()) {
      case "사업자등록증" -> List.of(
          field("상호", extract(text, "(?:상호|법인명|회사명)\\s*[:：]?\\s*([^\\n\\r]+)", "주식회사\\s?[가-힣A-Za-z0-9]+"), "p.1 상단", 94, "x32 y18 w42 h7", Severity.green),
          field("대표자명", extract(text, "대표자(?:명)?\\s*[:：]?\\s*([가-힣A-Za-z]{2,20})"), "p.1 본문", 93, "x30 y36 w24 h6", Severity.green),
          field("사업자번호", businessNumber(text), "p.1 등록번호", 94, "x28 y50 w34 h7", businessNumber(text).isBlank() ? Severity.yellow : Severity.green),
          field("사업장 주소", extract(text, "(?:주소|소재지|사업장)\\s*[:：]?\\s*([^\\n\\r]+)"), "p.1 소재지", 90, "x18 y64 w58 h8", Severity.green),
          field("업태", extract(text, "업태\\s*[:：]?\\s*([^\\n\\r]+)"), "p.1 업태", 80, "x18 y72 w28 h6", Severity.yellow),
          field("종목", extract(text, "종목\\s*[:：]?\\s*([^\\n\\r]+)"), "p.1 종목", 80, "x48 y72 w28 h6", Severity.yellow)
      );
      case "부가가치세 과세표준증명" -> List.of(
          field("사업자번호", businessNumber(text), "p.1 사업자번호", 92, "x25 y42 w35 h8", businessNumber(text).isBlank() ? Severity.yellow : Severity.green),
          field("과세기간", extract(text, "과세기간\\s*[:：]?\\s*([^\\n\\r]+)"), "p.1 과세기간", 88, "x24 y58 w38 h7", Severity.green),
          field("매출 과세표준", money(text, 0), "p.2 표", 86, "x62 y72 w26 h10", Severity.green),
          field("발급일자", date(text, 0), "p.1 발급일자", 86, "x42 y68 w26 h6", Severity.green)
      );
      case "국세 납세증명서", "지방세 납세증명서" -> taxCertificateFields(text);
      case "임대차계약서" -> List.of(
          field("임차인명", extract(text, "임차인\\s*[:：]?\\s*([가-힣A-Za-z]{2,30})"), "p.1 임차인", 88, "x18 y30 w24 h6", Severity.green),
          field("임대인명", extract(text, "임대인\\s*[:：]?\\s*([가-힣A-Za-z]{2,30})"), "p.1 임대인", 88, "x48 y30 w24 h6", Severity.green),
          field("소재지", extract(text, "(?:소재지|주소|목적물)\\s*[:：]?\\s*([^\\n\\r]+)"), "p.2 목적물", 91, "x16 y48 w62 h9", Severity.yellow),
          field("계약기간", extract(text, "계약기간\\s*[:：]?\\s*([^\\n\\r]+)"), "p.2 기간", 90, "x20 y62 w50 h7", Severity.green),
          field("보증금", money(text, 0), "p.2 보증금", 88, "x26 y74 w34 h7", Severity.green),
          field("월세", money(text, 1), "p.2 월세", 82, "x56 y74 w24 h7", Severity.yellow)
      );
      case "재무제표 최근 2개년" -> financialFields(text);
      default -> List.of(
          field("문서 유형", classification.label(), "분류 엔진", classification.confidence(), "n/a", Severity.yellow),
          field("처리 상태", "재업로드 또는 수동 라벨링 필요", "업로드 정책", classification.confidence(), "n/a", Severity.yellow)
      );
    };
  }

  private List<ExtractedField> englishBusinessRegistrationFields(String text) {
    return List.of(
        field("Company name", englishValue(text, "Company"), "dataset company", 94, "n/a", Severity.green),
        field("Representative", englishValue(text, "Representative"), "dataset representative", 93, "n/a", Severity.green),
        field("Business number", englishValue(text, "Business number"), "dataset business number", 94, "n/a", Severity.green),
        field("Business address", englishValue(text, "Business address"), "dataset address", 90, "n/a", Severity.green),
        field("Issue date", englishValue(text, "Issue date"), "dataset issue date", 90, "n/a", Severity.green)
    );
  }

  private List<ExtractedField> englishTaxCertificateFields(String text) {
    return List.of(
        field("Taxpayer", englishValue(text, "Taxpayer"), "dataset taxpayer", 93, "n/a", Severity.green),
        field("Business number", englishValue(text, "Business number"), "dataset business number", 92, "n/a", Severity.green),
        field("Arrears", englishValue(text, "Arrears"), "dataset arrears", 92, "n/a", Severity.green),
        field("Issue date", englishValue(text, "Issue date"), "dataset issue date", 90, "n/a", Severity.green),
        field("Valid until", englishValue(text, "Valid until"), "dataset valid until", 94, "n/a", Severity.green)
    );
  }

  private List<ExtractedField> englishLeaseFields(String text) {
    return List.of(
        field("Lessor", englishValue(text, "Lessor"), "dataset lessor", 88, "n/a", Severity.green),
        field("Lessee", englishValue(text, "Lessee"), "dataset lessee", 88, "n/a", Severity.green),
        field("Premises address", englishValue(text, "Premises address", "Premises"), "dataset premises address", 91, "n/a", Severity.green),
        field("Lease start", englishValue(text, "Lease start"), "dataset lease start", 90, "n/a", Severity.green),
        field("Lease end", englishValue(text, "Lease end"), "dataset lease end", 90, "n/a", Severity.green)
    );
  }

  private List<ExtractedField> englishFinancialFields(String text) {
    return List.of(
        field("Revenue", englishValue(text, "Revenue"), "dataset revenue", 90, "n/a", Severity.green),
        field("Debt", englishValue(text, "Debt"), "dataset debt", 90, "n/a", Severity.green),
        field("Equity", englishValue(text, "Equity"), "dataset equity", 90, "n/a", Severity.green),
        field("Debt ratio", englishValue(text, "Debt ratio"), "dataset debt ratio", 90, "n/a", Severity.green)
    );
  }

  private String englishValue(String text, String... labels) {
    if (text == null || text.isBlank()) return "";
    for (String label : labels) {
      Matcher matcher = Pattern.compile("(?im)^\\s*" + Pattern.quote(label) + "\\s*:\\s*(.+?)\\s*$").matcher(text);
      if (matcher.find()) return matcher.group(1).trim();
    }
    List<String> lines = lines(text);
    for (String label : labels) {
      for (int index = 0; index < lines.size() - 1; index += 1) {
        if (lines.get(index).equalsIgnoreCase(label)) {
          return lines.get(index + 1).trim();
        }
      }
    }
    for (String label : labels) {
      String prefix = label.toLowerCase(Locale.ROOT) + " ";
      for (String line : lines) {
        String normalized = line.toLowerCase(Locale.ROOT);
        if (!normalized.startsWith(prefix)) continue;
        String value = line.substring(label.length()).trim();
        if (!value.isBlank() && !looksLikeLongerLabel(label, value)) return value;
      }
    }
    return "";
  }

  private boolean looksLikeLongerLabel(String label, String value) {
    return "debt".equalsIgnoreCase(label) && value.toLowerCase(Locale.ROOT).startsWith("ratio ");
  }

  private List<ExtractedField> taxCertificateFields(String text) {
    String taxpayerName = taxpayerName(text);
    String registrationNumber = registrationNumber(text);
    String businessNumber = businessNumber(text);
    String address = taxAddress(text);
    String issuedDate = issuedDate(text);
    String expiryDate = expiryDate(text);
    String arrearsStatus = arrearsStatus(text);
    return List.of(
        field("납세자명", taxpayerName, "p.1 성명(법인명)", confidenceFor(taxpayerName, 93), "x28 y34 w18 h6", severityFor(taxpayerName)),
        field("등록번호", registrationNumber, "p.1 등록번호", confidenceFor(registrationNumber, 91), "x50 y34 w24 h6", severityFor(registrationNumber)),
        field("사업자번호", businessNumber, "p.1 사업자번호", confidenceFor(businessNumber, 90), "x25 y42 w35 h8", severityFor(businessNumber)),
        field("주소", address, "p.1 주소", confidenceFor(address, 85), "x20 y46 w55 h6", severityFor(address)),
        field("발급일", issuedDate, "p.1 접수/발급일시", confidenceFor(issuedDate, 90), "x42 y68 w26 h6", severityFor(issuedDate)),
        field("유효기간", expiryDate, "p.1 증명서 유효기간", confidenceFor(expiryDate, 94), "x48 y82 w26 h6", severityFor(expiryDate)),
        field("체납 여부", arrearsStatus, "p.1 체납/미납 내역", confidenceFor(arrearsStatus, 92), "x28 y58 w36 h6", severityFor(arrearsStatus))
    );
  }

  private int confidenceFor(String value, int base) {
    return value == null || value.isBlank() ? 52 : base;
  }

  private Severity severityFor(String value) {
    return value == null || value.isBlank() ? Severity.yellow : Severity.green;
  }

  private String taxpayerName(String text) {
    for (int index = 0; index < lines(text).size(); index++) {
      String line = lines(text).get(index);
      if (!containsAny(line, "성명", "법인명", "납세자", "Applicant")) continue;
      for (int cursor = index; cursor < Math.min(lines(text).size(), index + 5); cursor++) {
        String value = firstKoreanName(lines(text).get(cursor));
        if (!value.isBlank() && !isTaxLabel(value)) return value;
      }
    }
    return extract(text,
        "성명\\s*\\(\\s*법인명\\s*\\)[^가-힣]{0,30}([가-힣][가-힣A-Za-z0-9·() ]{1,39})",
        "납세자(?:명)?[^가-힣]{0,30}([가-힣][가-힣A-Za-z0-9·() ]{1,39})");
  }

  private String registrationNumber(String text) {
    Matcher masked = Pattern.compile("(?<!\\d)(\\d{6})\\s*-\\s*(\\*{7}|\\d{7})(?!\\d)").matcher(Optional.ofNullable(text).orElse(""));
    if (masked.find()) return masked.group(1) + "-*******";
    String focused = valueNearLabels(text, List.of("등록번호", "주민", "법인", "외국인"), Pattern.compile("(\\d{6})\\s*-?\\s*(\\d{7})"));
    String value = focused.isBlank() ? matchValue(Pattern.compile("(\\d{6})\\s*-?\\s*(\\d{7})"), text) : focused;
    String digits = digits(value);
    if (digits.length() == 13) return digits.substring(0, 6) + "-*******";
    return value;
  }

  private String taxAddress(String text) {
    String value = valueNearLabels(text, List.of("주소", "영업소", "Resident Address"), Pattern.compile("([가-힣A-Za-z0-9()·,\\- ]{4,90}(?:로|길|동|읍|면|리|번지)[가-힣A-Za-z0-9()·,\\- ]*)"));
    return value.replaceAll("\\s{2,}", " ").trim();
  }

  private String issuedDate(String text) {
    String value = dateNear(text, "접수일시|발급일(?:자)?|신청일시|Issue", 120);
    return value.isBlank() ? date(text, 0) : value;
  }

  private String expiryDate(String text) {
    String value = dateNear(text, "(?:증명서\\s*)?유효기간|Validity\\s*Period", 180);
    if (!value.isBlank()) return value;
    List<String> dates = allDates(text);
    return dates.isEmpty() ? "" : dates.get(dates.size() - 1);
  }

  private String arrearsStatus(String text) {
    if (text == null || text.isBlank()) return "";
    String compact = text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    if (compact.contains("해당사항없음") || compact.contains("none") || compact.contains("체납액이없음") || compact.contains("미납국세등이없음")) {
      return "체납 없음";
    }
    if (compact.contains("체납") || compact.contains("미납") || compact.contains("arrears")) {
      return "체납 확인 필요";
    }
    return "";
  }

  private List<ExtractedField> financialFields(String text) {
    String revenueCurrent = money(text, 0);
    String revenuePrevious = money(text, 1);
    double current = amount(revenueCurrent);
    double previous = amount(revenuePrevious);
    String delta = current > 0 && previous > 0 ? String.format(Locale.ROOT, "%.1f%%", ((current - previous) / previous) * 100) : "미확인";
    return List.of(
        field("2025 매출액", revenueCurrent, "p.3 손익계산서", 90, "x60 y42 w24 h8", Severity.yellow),
        field("2024 매출액", revenuePrevious, "p.3 손익계산서", 90, "x60 y52 w24 h8", Severity.green),
        field("매출 증감률", delta, "계산 필드", delta.equals("미확인") ? 50 : 100, "rule: revenue_delta", Severity.yellow),
        field("영업이익", money(text, 2), "p.3 손익계산서", 82, "x60 y62 w24 h8", Severity.yellow),
        field("당기순이익", money(text, 3), "p.3 손익계산서", 82, "x60 y72 w24 h8", Severity.yellow),
        field("자산", money(text, 4), "p.2 재무상태표", 82, "x42 y54 w24 h8", Severity.green),
        field("부채", money(text, 5), "p.2 재무상태표", 82, "x62 y54 w24 h8", Severity.yellow),
        field("자본", money(text, 6), "p.2 재무상태표", 82, "x72 y54 w24 h8", Severity.green),
        field("부채비율", extract(text, "부채비율\\s*[:：]?\\s*(-?\\d+(?:\\.\\d+)?%?)"), "p.2 재무상태표", 88, "x62 y64 w16 h8", Severity.yellow)
    );
  }

  private ExtractedField field(String label, String value, String evidence, int confidence, String bbox, Severity severity) {
    return new ExtractedField(label, value == null || value.isBlank() ? "미확인" : value.trim(), evidence, confidence, bbox, severity);
  }

  private boolean matches(String corpus, String... needles) {
    for (String needle : needles) {
      if (corpus.contains(needle.toLowerCase(Locale.ROOT))) return true;
    }
    return false;
  }

  private int confidence(String text, int base) {
    return text == null || text.isBlank() ? 58 : base;
  }

  private String extract(String text, String... regexes) {
    if (text == null) return "";
    for (String regex : regexes) {
      Matcher matcher = Pattern.compile(regex).matcher(text);
      if (matcher.find()) return matcher.group(1).trim();
    }
    return "";
  }

  private List<String> lines(String text) {
    if (text == null || text.isBlank()) return List.of();
    return text.lines()
        .map(this::stripBbox)
        .map(String::trim)
        .filter(line -> !line.isBlank())
        .toList();
  }

  private String stripBbox(String line) {
    return line == null ? "" : line.replaceFirst("^\\[p\\.\\d+\\s+x[^\\]]+\\]\\s*", "");
  }

  private boolean containsAny(String value, String... needles) {
    if (value == null) return false;
    String lower = value.toLowerCase(Locale.ROOT);
    for (String needle : needles) {
      if (lower.contains(needle.toLowerCase(Locale.ROOT))) return true;
    }
    return false;
  }

  private String firstKoreanName(String value) {
    if (value == null || value.isBlank()) return "";
    Matcher matcher = Pattern.compile("([가-힣][가-힣A-Za-z0-9·()]{1,39}(?:[ \\t][가-힣A-Za-z0-9·()]{1,20})?)").matcher(value);
    return matcher.find() ? matcher.group(1).trim() : "";
  }

  private boolean isTaxLabel(String value) {
    return containsAny(value, "성명", "법인명", "납세자", "등록번호", "주소", "영업소", "Resident", "Corporation", "Applicant", "Name");
  }

  private String valueNearLabels(String text, List<String> labels, Pattern valuePattern) {
    List<String> items = lines(text);
    for (int index = 0; index < items.size(); index++) {
      String line = items.get(index);
      if (labels.stream().noneMatch(label -> containsAny(line, label))) continue;
      for (int cursor = index; cursor < Math.min(items.size(), index + 6); cursor++) {
        String value = matchValue(valuePattern, items.get(cursor));
        if (!value.isBlank()) return value;
      }
    }
    return "";
  }

  private String matchValue(Pattern pattern, String value) {
    Matcher matcher = pattern.matcher(Optional.ofNullable(value).orElse(""));
    if (!matcher.find()) return "";
    if (matcher.groupCount() >= 2 && matcher.group(1).matches("\\d+") && matcher.group(2).matches("\\d+|\\*+")) {
      return matcher.group(1) + "-" + matcher.group(2);
    }
    return (matcher.groupCount() == 0 ? matcher.group() : matcher.group(1)).trim();
  }

  private String businessNumber(String text) {
    if (text == null) return "";
    Matcher labeled = Pattern.compile("사업자(?:등록)?번호[^0-9]{0,15}(\\d{3})[-\\s]?(\\d{2})[-\\s]?(\\d{5})").matcher(text);
    if (labeled.find()) return labeled.group(1) + "-" + labeled.group(2) + "-" + labeled.group(3);
    Matcher matcher = Pattern.compile("\\b(\\d{3})-(\\d{2})-(\\d{5})\\b").matcher(text);
    return matcher.find() ? matcher.group() : "";
  }

  private String date(String text, int index) {
    List<String> dates = allDates(text);
    return dates.size() > index ? dates.get(index) : "";
  }

  private String dateNear(String text, String labelRegex, int window) {
    if (text == null || text.isBlank()) return "";
    Matcher label = Pattern.compile(labelRegex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
    while (label.find()) {
      int start = label.end();
      int end = Math.min(text.length(), start + window);
      String value = firstDate(text.substring(start, end));
      if (!value.isBlank()) return value;
    }
    return "";
  }

  private String firstDate(String text) {
    List<String> dates = allDates(text);
    return dates.isEmpty() ? "" : dates.get(0);
  }

  private List<String> allDates(String text) {
    if (text == null || text.isBlank()) return List.of();
    Matcher matcher = Pattern.compile("(20\\d{2})\\D{0,20}(\\d{1,2})\\D{0,20}(\\d{1,2})").matcher(text);
    List<String> dates = new ArrayList<>();
    while (matcher.find()) {
      String date = normalizeDate(matcher.group(1), matcher.group(2), matcher.group(3));
      if (!date.isBlank()) dates.add(date);
    }
    return dates;
  }

  private String normalizeDate(String year, String month, String day) {
    try {
      LocalDate date = LocalDate.of(Integer.parseInt(year), Integer.parseInt(month), Integer.parseInt(day));
      return date.toString();
    } catch (Exception ignored) {
      return "";
    }
  }

  private String digits(String value) {
    return value == null ? "" : value.replaceAll("[^0-9]", "");
  }

  private String money(String text, int index) {
    if (text == null) return "";
    Matcher matcher = Pattern.compile("-?[\\d,]+(?:\\.\\d+)?\\s?(?:원|억원|백만원)?").matcher(text);
    int cursor = 0;
    while (matcher.find()) {
      String value = matcher.group().trim();
      if (value.replaceAll("[^\\d]", "").length() >= 4 && cursor++ == index) return value;
    }
    return "";
  }

  private double amount(String value) {
    if (value == null || value.isBlank()) return 0;
    double number;
    try {
      number = Double.parseDouble(value.replace(",", "").replaceAll("[^0-9.-]", ""));
    } catch (NumberFormatException error) {
      return 0;
    }
    if (value.contains("억")) return number * 100_000_000d;
    if (value.contains("백만")) return number * 1_000_000d;
    return number;
  }

  private String truncate(String value, int max) {
    if (value == null) return "";
    return value.length() <= max ? value : value.substring(0, max);
  }
}

interface CreditReviewRule {
  String ruleId();
  ValidationResult evaluate(RuleContext context);
}

record RuleContext(List<DocumentFile> documents) {}

record RegisteredCreditReviewRule(String ruleId, Function<RuleContext, ValidationResult> evaluator) implements CreditReviewRule {
  @Override
  public ValidationResult evaluate(RuleContext context) {
    return evaluator.apply(context);
  }
}

@Service
class RuleEngineService {
  private final RuleThresholdService thresholds;
  private final NormalizationService normalization;
  private final List<CreditReviewRule> registry;

  RuleEngineService() {
    this(new RuleThresholdService(), new NormalizationService());
  }

  @Autowired
  RuleEngineService(RuleThresholdService thresholds, NormalizationService normalization) {
    this.thresholds = thresholds;
    this.normalization = normalization;
    this.registry = List.of(
        registeredRule("business-number", this::businessNumberRule),
        registeredRule("representative", this::representativeRule),
        registeredRule("address", this::addressRule),
        registeredRule("national-tax", this::nationalTaxExpiryRule),
        registeredRule("local-tax", this::localTaxExpiryRule),
        registeredRule("national-tax-arrears", this::nationalTaxArrearsRule),
        registeredRule("local-tax-arrears", this::localTaxArrearsRule),
        registeredRule("revenue", this::revenueRule),
        registeredRule("debt", this::debtRule),
        registeredRule("lease-expiry", this::leaseExpiryRule),
        registeredRule("recent-issue", this::recentIssueRule),
        registeredRule("required-documents", this::requiredDocumentsRule),
        registeredRule("ocr-confidence", this::ocrConfidenceRule),
        registeredRule("capital-impairment", this::capitalImpairmentRule),
        registeredRule("issuer-verification", this::issuerVerificationRule),
        registeredRule("human-approval", this::humanApprovalRule)
    );
  }

  private CreditReviewRule registeredRule(String ruleId, Function<RuleContext, ValidationResult> evaluator) {
    return new RegisteredCreditReviewRule(ruleId, evaluator);
  }

  List<String> registeredRuleIds() {
    return registry.stream().map(CreditReviewRule::ruleId).toList();
  }

  List<ValidationResult> evaluate(List<DocumentFile> documents) {
    RuleContext context = new RuleContext(documents);
    return registry.stream().map(rule -> rule.evaluate(context)).toList();
  }

  private ValidationResult businessNumberRule(RuleContext context) {
    List<ValidationResult> results = new ArrayList<>();
    compareBusinessNumber(results, firstBusinessNumber(businessDocument(context.documents())), firstBusinessNumber(vatDocument(context.documents())));
    return results.get(0);
  }

  private ValidationResult representativeRule(RuleContext context) {
    List<ValidationResult> results = new ArrayList<>();
    compareRepresentative(results, firstName(businessDocument(context.documents())), firstName(nationalTaxDocument(context.documents())), firstName(localTaxDocument(context.documents())));
    return results.get(0);
  }

  private ValidationResult addressRule(RuleContext context) {
    List<ValidationResult> results = new ArrayList<>();
    compareAddress(results, firstAddress(businessDocument(context.documents())), firstAddress(leaseDocument(context.documents())));
    return results.get(0);
  }

  private ValidationResult nationalTaxExpiryRule(RuleContext context) {
    List<ValidationResult> results = new ArrayList<>();
    compareExpiry(results, "national-tax", "National tax certificate", expiryDate(nationalTaxDocument(context.documents())), "national tax expiry field");
    return results.get(0);
  }

  private ValidationResult localTaxExpiryRule(RuleContext context) {
    List<ValidationResult> results = new ArrayList<>();
    compareExpiry(results, "local-tax", "Local tax certificate", expiryDate(localTaxDocument(context.documents())), "local tax expiry field");
    return results.get(0);
  }

  private ValidationResult nationalTaxArrearsRule(RuleContext context) {
    List<ValidationResult> results = new ArrayList<>();
    compareTaxArrears(results, "national-tax-arrears", "National tax certificate", arrearsText(nationalTaxDocument(context.documents())), "national tax arrears field");
    return results.get(0);
  }

  private ValidationResult localTaxArrearsRule(RuleContext context) {
    List<ValidationResult> results = new ArrayList<>();
    compareTaxArrears(results, "local-tax-arrears", "Local tax certificate", arrearsText(localTaxDocument(context.documents())), "local tax arrears field");
    return results.get(0);
  }

  private ValidationResult revenueRule(RuleContext context) {
    List<ValidationResult> results = new ArrayList<>();
    compareRevenue(results, negativePercent(financeDocument(context.documents())));
    return results.get(0);
  }

  private ValidationResult debtRule(RuleContext context) {
    List<ValidationResult> results = new ArrayList<>();
    compareDebt(results, positivePercent(financeDocument(context.documents())));
    return results.get(0);
  }

  private ValidationResult leaseExpiryRule(RuleContext context) {
    DocumentFile lease = leaseDocument(context.documents());
    String expiry = lastDate(lease);
    if (missing(expiry)) {
      return rule("lease-expiry", Severity.yellow, "Lease expiry evidence missing", "Lease contract expiry date could not be extracted.", "lease contract period field", "Confirm the original contract period.");
    }
    try {
      LocalDate date = LocalDate.parse(expiry.substring(0, Math.min(10, expiry.length())));
      long days = ChronoUnit.DAYS.between(LocalDate.now(), date);
      if (days < 0) return rule("lease-expiry", Severity.red, "Lease contract expired", "The extracted lease end date is before today: " + expiry, "lease contract period field", "Request a renewed lease contract.");
      if (days <= thresholds.yellow("lease-expiry") * 31) return rule("lease-expiry", Severity.yellow, "Lease contract expires soon", "The extracted lease end date is within the configured caution window: " + expiry, "lease contract period field", "Confirm renewal status.");
      return rule("lease-expiry", Severity.green, "Lease contract period valid", "The extracted lease end date is still valid: " + expiry, "lease contract period field", "No additional action.");
    } catch (Exception ignored) {
      return rule("lease-expiry", Severity.yellow, "Lease expiry date needs review", "The extracted lease date format could not be parsed: " + expiry, "lease contract period field", "Confirm the date in the source document.");
    }
  }

  private ValidationResult recentIssueRule(RuleContext context) {
    List<String> dates = context.documents().stream().map(this::firstDate).filter(value -> !value.isBlank()).toList();
    if (dates.isEmpty()) {
      return rule("recent-issue", Severity.yellow, "Issue date evidence missing", "No issue date was found in the uploaded package.", "issue date fields", "Confirm recently issued certificates.");
    }
    long maxAge = dates.stream().mapToLong(value -> {
      try {
        return ChronoUnit.DAYS.between(LocalDate.parse(value.substring(0, Math.min(10, value.length()))), LocalDate.now());
      } catch (Exception ignored) {
        return Long.MAX_VALUE;
      }
    }).max().orElse(Long.MAX_VALUE);
    if (maxAge <= thresholds.green("recent-issue")) return rule("recent-issue", Severity.green, "Documents recently issued", "All detected issue dates are within the green threshold.", "issue date fields", "No additional action.");
    if (maxAge <= thresholds.yellow("recent-issue")) return rule("recent-issue", Severity.yellow, "Some issue dates need review", "At least one document is outside the green issue-date threshold.", "issue date fields", "Confirm internal freshness policy.");
    return rule("recent-issue", Severity.red, "Old issue date detected", "At least one document exceeds the configured issue-date caution threshold.", "issue date fields", "Request a newly issued document.");
  }

  private ValidationResult requiredDocumentsRule(RuleContext context) {
    Map<String, String> required = Map.of(
        "business", "사업자등록증",
        "vat", "부가가치세 과세표준증명",
        "national-tax", "국세 납세증명서",
        "local-tax", "지방세 납세증명서",
        "lease", "임대차계약서",
        "financial", "재무제표"
    );
    List<String> present = context.documents().stream().map(this::canonicalDocumentType).filter(value -> !value.isBlank()).toList();
    List<String> missing = required.entrySet().stream()
        .filter(entry -> !present.contains(entry.getKey()))
        .map(Map.Entry::getValue)
        .toList();
    if (missing.isEmpty()) {
      return rule("required-documents", Severity.green, "필수 서류 패키지 완비", "국내 여신 사전검토 필수 서류 6종이 모두 업로드되었습니다.", "document package", "추가 조치 없음");
    }
    return rule("required-documents", Severity.yellow, "필수 서류 누락", "누락 서류: " + String.join(", ", missing), "document package", "누락 서류 업로드 요청");
  }

  private ValidationResult ocrConfidenceRule(RuleContext context) {
    List<ExtractedField> fields = context.documents().stream().flatMap(document -> document.fields.stream()).toList();
    if (fields.isEmpty()) {
      return rule("ocr-confidence", Severity.yellow, "OCR 신뢰도 자료 부족", "추출 필드가 없어 OCR 신뢰도를 산정할 수 없습니다.", "OCR confidence", "문서 품질 또는 OCR 결과 확인");
    }
    int average = Math.round((float) fields.stream().mapToInt(field -> field.confidence).average().orElse(0));
    if (average >= thresholds.green("ocr-field-confidence")) {
      return rule("ocr-confidence", Severity.green, "OCR 신뢰도 기준 통과", "핵심 필드 평균 신뢰도가 " + average + "%입니다.", "OCR confidence", "추가 조치 없음");
    }
    if (average >= thresholds.yellow("ocr-field-confidence")) {
      return rule("ocr-confidence", Severity.yellow, "OCR 신뢰도 확인 필요", "핵심 필드 평균 신뢰도가 " + average + "%입니다.", "OCR confidence", "낮은 신뢰도 필드 원문 대조");
    }
    return rule("ocr-confidence", Severity.red, "OCR 신뢰도 미달", "핵심 필드 평균 신뢰도가 " + average + "%로 기준 미달입니다.", "OCR confidence", "문서 재업로드 또는 OCR 결과 수동 보정");
  }

  private ValidationResult capitalImpairmentRule(RuleContext context) {
    DocumentFile financial = financeDocument(context.documents());
    if (financial == null) {
      return rule("capital-impairment", Severity.yellow, "자본잠식 자료 부족", "재무제표가 없어 자본잠식 여부를 확인할 수 없습니다.", "재무제표 자본 항목", "재무제표 업로드 요청");
    }
    Optional<String> equity = financial.fields.stream()
        .filter(field -> labelContains(field.label, "equity", "capital", "자본"))
        .map(ExtractedField::canonicalValue)
        .filter(value -> !value.isBlank())
        .findFirst();
    if (equity.isEmpty()) {
      return rule("capital-impairment", Severity.yellow, "자본 항목 자료 부족", "재무제표에서 자본 항목을 추출하지 못했습니다.", "재무제표 자본 항목", "자본 항목 OCR/수동 입력 확인");
    }
    double value = moneyNumber(equity.get());
    if (!Double.isNaN(value) && value < 0) {
      return rule("capital-impairment", Severity.red, "자본잠식 가능성", "추출 자본 값이 음수입니다: " + equity.get(), "재무제표 자본 항목", "재무 담당자 검토 의견 필수");
    }
    return rule("capital-impairment", Severity.green, "자본잠식 징후 없음", "추출 자본 값이 음수로 확인되지 않았습니다.", "재무제표 자본 항목", "추가 조치 없음");
  }

  private ValidationResult issuerVerificationRule(RuleContext context) {
    List<DocumentFile> known = context.documents().stream().filter(document -> !canonicalDocumentType(document).isBlank()).toList();
    if (known.isEmpty()) {
      return rule("issuer-verification", Severity.yellow, "발급기관 확인 자료 부족", "문서 유형이 충분히 분류되지 않아 발급기관 문구를 확인할 수 없습니다.", "document issuer text", "문서 분류와 원문 확인");
    }
    long suspicious = known.stream().filter(document -> !issuerMatches(document)).count();
    if (suspicious == 0) {
      return rule("issuer-verification", Severity.green, "발급기관 문구 확인", "분류된 문서의 발급기관/문서명 문구가 기대 패턴과 일치합니다.", "document issuer text", "추가 조치 없음");
    }
    return rule("issuer-verification", Severity.yellow, "발급기관 문구 확인 필요", suspicious + "개 문서의 발급기관/문서명 문구가 표준 패턴과 다릅니다.", "document issuer text", "원문 문서명과 발급기관 확인");
  }

  private ValidationResult humanApprovalRule(RuleContext context) {
    return rule("human-approval", Severity.yellow, "담당자 최종 승인 대기", "AI/OCR/룰 엔진 결과는 초안이며 담당자 최종 확인이 필요합니다.", "approval workflow", "보고서 다운로드/API 전송 전 담당자 승인");
  }

  private DocumentFile businessDocument(List<DocumentFile> documents) {
    return byCanonicalType(documents, "business");
  }

  private DocumentFile vatDocument(List<DocumentFile> documents) {
    return byCanonicalType(documents, "vat");
  }

  private List<DocumentFile> taxDocuments(List<DocumentFile> documents) {
    return documents.stream()
        .filter(document -> canonicalDocumentType(document).equals("national-tax") || canonicalDocumentType(document).equals("local-tax"))
        .toList();
  }

  private DocumentFile nationalTaxDocument(List<DocumentFile> documents) {
    return byCanonicalType(documents, "national-tax");
  }

  private DocumentFile localTaxDocument(List<DocumentFile> documents) {
    return byCanonicalType(documents, "local-tax");
  }

  private DocumentFile leaseDocument(List<DocumentFile> documents) {
    return byCanonicalType(documents, "lease");
  }

  private DocumentFile financeDocument(List<DocumentFile> documents) {
    return byCanonicalType(documents, "financial");
  }

  private DocumentFile byCanonicalType(List<DocumentFile> documents, String type) {
    return documents.stream()
        .filter(document -> canonicalDocumentType(document).equals(type))
        .findFirst()
        .orElse(null);
  }

  private String canonicalDocumentType(DocumentFile document) {
    if (document == null) return "";
    String value = String.join(" ",
        Optional.ofNullable(document.documentType).orElse(""),
        Optional.ofNullable(document.label).orElse(""),
        Optional.ofNullable(document.fileName).orElse("")
    ).toLowerCase(Locale.ROOT);
    if (value.contains("business_registration") || value.contains("business-registration") || value.contains("business registration") || value.contains("business license") || value.contains("사업자")) return "business";
    if (value.contains("vat") || value.contains("value added") || value.contains("부가")) return "vat";
    if (value.contains("national_tax") || value.contains("national-tax") || value.contains("national tax") || value.contains("국세")) return "national-tax";
    if (value.contains("local_tax") || value.contains("local-tax") || value.contains("local tax") || value.contains("지방세")) return "local-tax";
    if (value.contains("lease_contract") || value.contains("lease-contract") || value.contains("lease") || value.contains("rent") || value.contains("임대")) return "lease";
    if (value.contains("financial_statement") || value.contains("financial-statement") || value.contains("financial statement") || value.contains("재무")) return "financial";
    return "";
  }

  private DocumentFile at(List<DocumentFile> documents, int index) {
    return index >= 0 && index < documents.size() ? documents.get(index) : null;
  }

  private String firstBusinessNumber(DocumentFile document) {
    if (document == null) return "";
    return document.fields.stream()
        .map(ExtractedField::canonicalValue)
        .map(normalization::businessNumber)
        .filter(value -> !value.isBlank())
        .findFirst()
        .orElse("");
  }

  private String firstName(DocumentFile document) {
    if (document == null) return "";
    return document.fields.stream()
        .map(ExtractedField::canonicalValue)
        .filter(value -> normalization.businessNumber(value).isBlank())
        .filter(value -> firstDateText(value).isBlank())
        .filter(value -> Double.isNaN(percent(value)))
        .filter(value -> value.length() <= 30)
        .findFirst()
        .orElse("");
  }

  private String firstAddress(DocumentFile document) {
    if (document == null) return "";
    Optional<String> labelledAddress = document.fields.stream()
        .filter(field -> addressLabel(field.label))
        .map(ExtractedField::canonicalValue)
        .filter(value -> !value.isBlank())
        .findFirst();
    if (labelledAddress.isPresent()) return labelledAddress.get();
    return document.fields.stream()
        .map(ExtractedField::canonicalValue)
        .filter(value -> normalization.businessNumber(value).isBlank())
        .filter(value -> firstDateText(value).isBlank())
        .filter(value -> Double.isNaN(percent(value)))
        .filter(value -> value.length() > 12)
        .max(Comparator.comparingInt(String::length))
        .orElse("");
  }

  private boolean addressLabel(String label) {
    String key = label == null ? "" : label.toLowerCase(Locale.ROOT);
    return key.contains("address") || key.contains("premises") || key.contains("location") || key.contains("주소") || key.contains("소재");
  }

  private String firstDate(DocumentFile document) {
    if (document == null) return "";
    return document.fields.stream()
        .map(this::firstDateValue)
        .filter(value -> !value.isBlank())
        .findFirst()
        .orElse("");
  }

  private String expiryDate(DocumentFile document) {
    if (document == null) return "";
    String labelled = document.fields.stream()
        .filter(field -> expiryLabel(field.label))
        .map(this::firstDateValue)
        .filter(value -> !value.isBlank())
        .findFirst()
        .orElse("");
    return labelled.isBlank() ? lastDate(document) : labelled;
  }

  private boolean expiryLabel(String label) {
    String key = label == null ? "" : label.toLowerCase(Locale.ROOT);
    return key.contains("valid") || key.contains("expiry") || key.contains("유효") || key.contains("만료");
  }

  private String lastDate(DocumentFile document) {
    if (document == null) return "";
    return document.fields.stream()
        .map(field -> allDates(field.effectiveValue()))
        .flatMap(List::stream)
        .reduce((first, second) -> second)
        .orElse("");
  }

  private String firstDateValue(ExtractedField field) {
    return field == null ? "" : firstDateText(field.canonicalValue());
  }

  private String firstDateText(String value) {
    List<String> dates = allDates(value);
    return dates.isEmpty() ? "" : dates.get(0);
  }

  private List<String> allDates(String value) {
    if (value == null) return List.of();
    List<String> dates = new ArrayList<>();
    Matcher matcher = Pattern.compile("(20\\d{2})\\D{0,4}(\\d{1,2})\\D{0,4}(\\d{1,2})").matcher(value);
    while (matcher.find()) {
      try {
        dates.add(LocalDate.of(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3))).toString());
      } catch (Exception ignored) {
      }
    }
    return dates;
  }

  private String arrearsText(DocumentFile document) {
    if (document == null) return "";
    return document.fields.stream()
        .map(this::arrearsCandidate)
        .filter(value -> !value.isBlank())
        .max(Comparator.comparingInt(String::length))
        .orElse("");
  }

  private String arrearsCandidate(ExtractedField field) {
    if (field == null) return "";
    String value = field.effectiveValue();
    String normalized = normalize(value);
    if (normalized.contains("none")
        || normalized.contains("noarrears")
        || normalized.contains("\uD574\uB2F9\uC0AC\uD56D\uC5C6\uC74C")
        || normalized.contains("\uCCB4\uB0A9\uC561\uC5C6\uC74C")
        || normalized.contains("\uC5C6\uC74C")) {
      return value;
    }
    return "";
  }

  private String negativePercent(DocumentFile document) {
    if (document == null) return "";
    return document.fields.stream()
        .map(ExtractedField::effectiveValue)
        .filter(value -> percent(value) < 0)
        .findFirst()
        .orElse("");
  }

  private String positivePercent(DocumentFile document) {
    if (document == null) return "";
    return document.fields.stream()
        .map(ExtractedField::effectiveValue)
        .filter(value -> percent(value) > 0)
        .findFirst()
        .orElse("");
  }

  private void compareBusinessNumber(List<ValidationResult> results, String a, String b) {
    if (missing(a) || missing(b)) {
      results.add(rule("business-number", Severity.yellow, "사업자번호 정합성 자료 부족", "사업자번호를 충분히 추출하지 못했습니다.", "사업자등록증/부가세 p.1", "원문 OCR 또는 수동 입력으로 재검증"));
    } else if (digits(a).equals(digits(b))) {
      results.add(rule("business-number", Severity.green, "사업자번호 정합성 일치", "사업자등록증과 부가세 증명의 사업자번호가 일치합니다.", "사업자등록증 p.1, 부가세 p.1", "추가 조치 없음"));
    } else {
      results.add(rule("business-number", Severity.red, "사업자번호 정합성 불일치", "부가가치세 과세표준증명의 사업자번호가 사업자등록증과 다릅니다.", "부가세 p.1 사업자번호", "원문 대조 후 고객 재전송 여부 확인"));
    }
  }

  private void compareRepresentative(List<ValidationResult> results, String business, String national, String local) {
    if (missing(business) || missing(national) || missing(local)) {
      results.add(rule("representative", Severity.yellow, "대표자명/납세자명 자료 부족", "대표자명 또는 납세자명을 일부 문서에서 추출하지 못했습니다.", "사업자등록증/납세증명서 p.1", "누락 필드 수동 확인"));
    } else if (normalization.name(business).equals(normalization.name(national)) && normalization.name(business).equals(normalization.name(local))) {
      results.add(rule("representative", Severity.green, "대표자명/납세자명 일치", "사업자등록증 대표자명과 국세·지방세 납세자명이 일치합니다.", "사업자등록증 p.1, 납세증명서 p.1", "추가 조치 없음"));
    } else {
      results.add(rule("representative", Severity.red, "대표자명/납세자명 불일치", "대표자명 또는 납세자명이 일치하지 않습니다.", "사업자등록증 p.1, 납세증명서 p.1", "원문 대조 및 고객 확인"));
    }
  }

  private void compareAddress(List<ValidationResult> results, String a, String b) {
    int similarity = normalization.addressSimilarity(a, b);
    if (missing(a) || missing(b)) {
      results.add(rule("address", Severity.yellow, "주소/소재지 자료 부족", "사업장 주소 또는 임대차계약서 소재지를 추출하지 못했습니다.", "사업자등록증 p.1, 임대차계약서 p.2", "소재지 OCR 재확인"));
    } else if (similarity >= thresholds.green("address")) {
      results.add(rule("address", Severity.green, "주소/소재지 일치", "사업자등록증 주소와 임대차계약서 소재지가 정규화 후 일치합니다.", "사업자등록증 p.1, 임대차계약서 p.2", "원문 근거 링크 확인"));
    } else {
      results.add(rule("address", Severity.yellow, "주소/소재지 불일치 가능성", "사업장 주소와 임대차계약서 소재지가 다를 수 있습니다.", "사업자등록증 p.1, 임대차계약서 p.2", "소재지 변경 여부 확인"));
    }
  }

  private void compareExpiry(List<ValidationResult> results, String id, String label, String expiry, String evidence) {
    if (missing(expiry)) {
      results.add(rule(id, Severity.yellow, label + " 유효기간 자료 부족", label + " 유효기간을 추출하지 못했습니다.", evidence, "발급본 재확인"));
      return;
    }
    LocalDate today = LocalDate.now();
    try {
      LocalDate date = LocalDate.parse(expiry.substring(0, Math.min(10, expiry.length())));
      if (date.isBefore(today)) {
        results.add(rule(id, Severity.red, label + " 유효기간 만료", "유효기간 " + expiry + "이 현재일 이후가 아닙니다.", evidence, "재발급 요청 완료 체크 필요"));
      } else {
        results.add(rule(id, Severity.green, label + " 유효", "유효기간 " + expiry + "이 현재일 이후입니다.", evidence, "추가 조치 없음"));
      }
    } catch (Exception ignored) {
      results.add(rule(id, Severity.yellow, label + " 유효기간 확인 필요", "유효기간 날짜 형식을 확인해야 합니다.", evidence, "발급본 재확인"));
    }
  }

  private void compareTaxArrears(List<ValidationResult> results, String id, String label, String arrears, String evidence) {
    if (missing(arrears)) {
      results.add(rule(id, Severity.yellow, label + " 체납 여부 자료 부족", label + " 체납/미납 여부를 추출하지 못했습니다.", evidence, "원문 표와 체납 항목 수동 확인"));
      return;
    }
    String normalized = normalize(arrears);
    if (normalized.contains("없음") || normalized.contains("none") || normalized.contains("완납")) {
      results.add(rule(id, Severity.green, label + " 체납 없음", label + "에서 체납 또는 미납 내역 없음이 확인되었습니다.", evidence, "추가 조치 없음"));
    } else if (normalized.contains("체납") || normalized.contains("미납") || normalized.contains("arrears")) {
      results.add(rule(id, Severity.red, label + " 체납 확인 필요", label + "에서 체납/미납 가능성이 감지되었습니다.", evidence, "원문 대조 후 재발급 또는 고객 소명 요청"));
    } else {
      results.add(rule(id, Severity.yellow, label + " 체납 문구 확인 필요", label + " 체납 여부 문구가 표준 패턴과 다릅니다.", evidence, "담당자 원문 확인"));
    }
  }

  private void compareRevenue(List<ValidationResult> results, String delta) {
    double value = percent(delta);
    if (Double.isNaN(value)) {
      results.add(rule("revenue", Severity.yellow, "매출 추세 자료 부족", "최근 2개년 매출액 또는 매출 증감률을 계산하지 못했습니다.", "재무제표 p.3 손익계산서", "재무제표 OCR/입력값 확인"));
    } else if (value <= thresholds.yellow("revenue")) {
      results.add(rule("revenue", Severity.yellow, "매출 급감 경고", "전년 대비 매출이 급감했습니다. 추가 확인이 필요합니다.", "재무제표 p.3 손익계산서", "영업 현황 메모 확인"));
    } else {
      results.add(rule("revenue", Severity.green, "매출 추세 정상 범위", "최근 매출 증감률이 내부 임계값 안에 있습니다.", "재무제표 p.3 손익계산서", "추가 조치 없음"));
    }
  }

  private void compareDebt(List<ValidationResult> results, String debt) {
    double value = percent(debt);
    if (Double.isNaN(value)) {
      results.add(rule("debt", Severity.yellow, "부채비율 자료 부족", "부채비율을 추출하지 못했습니다.", "재무제표 p.2 재무상태표", "재무제표 OCR/입력값 확인"));
    } else if (value > thresholds.yellow("debt")) {
      results.add(rule("debt", Severity.yellow, "부채비율 경고", "부채비율이 높습니다. 심사자 검토가 필요합니다.", "재무제표 p.2 재무상태표", "재무 경고 의견 기재"));
    } else {
      results.add(rule("debt", Severity.green, "부채비율 정상 범위", "부채비율이 내부 임계값 안에 있습니다.", "재무제표 p.2 재무상태표", "추가 조치 없음"));
    }
  }

  private ValidationResult rule(String id, Severity severity, String title, String detail, String evidence, String ownerAction) {
    return new ValidationResult(id, severity, title, detail, evidence, ownerAction);
  }

  private boolean labelContains(String label, String... needles) {
    String key = label == null ? "" : label.toLowerCase(Locale.ROOT);
    for (String needle : needles) {
      if (key.contains(needle.toLowerCase(Locale.ROOT))) return true;
    }
    return false;
  }

  private double moneyNumber(String value) {
    if (value == null) return Double.NaN;
    try {
      return Double.parseDouble(value.replaceAll("[^0-9.-]", ""));
    } catch (NumberFormatException error) {
      return Double.NaN;
    }
  }

  private boolean issuerMatches(DocumentFile document) {
    String type = canonicalDocumentType(document);
    String text = String.join(" ", Optional.ofNullable(document.previewText).orElse(""), Optional.ofNullable(document.label).orElse(""), Optional.ofNullable(document.documentType).orElse(""));
    String lower = text.toLowerCase(Locale.ROOT);
    if (type.equals("business")) return text.contains("사업자") || lower.contains("business");
    if (type.equals("vat")) return text.contains("부가") || lower.contains("vat") || lower.contains("value added");
    if (type.equals("national-tax")) return text.contains("국세") || text.contains("납세") || lower.contains("national-tax") || lower.contains("national tax");
    if (type.equals("local-tax")) return text.contains("지방세") || text.contains("납세") || lower.contains("local-tax") || lower.contains("local tax");
    if (type.equals("lease")) return text.contains("임대") || lower.contains("lease");
    if (type.equals("financial")) return text.contains("재무") || text.contains("재무상태") || lower.contains("financial");
    return true;
  }

  private DocumentFile byType(List<DocumentFile> documents, String type) {
    return documents.stream().filter(doc -> doc.documentType.equals(type) || doc.label.equals(type)).findFirst().orElse(null);
  }

  private String value(DocumentFile document, String label) {
    if (document == null) return "";
    return document.fields.stream().filter(field -> field.label.equals(label)).map(ExtractedField::effectiveValue).findFirst().orElse("");
  }

  private boolean missing(String value) {
    return value == null || value.isBlank() || value.equals("미확인");
  }

  private String digits(String value) {
    return value == null ? "" : value.replaceAll("[^0-9]", "");
  }

  private String normalize(String value) {
    return value == null ? "" : value.replaceAll("\\s+", "").replace("서울특별시", "서울시").toLowerCase(Locale.ROOT);
  }

  private double percent(String value) {
    if (value == null) return Double.NaN;
    try {
      return Double.parseDouble(value.replaceAll("[^0-9.-]", ""));
    } catch (NumberFormatException error) {
      return Double.NaN;
    }
  }
}

@Service
class ReportNarrativeService {
  private static final Logger LOG = LoggerFactory.getLogger(ReportNarrativeService.class);
  private final AiProperties properties;
  private final ObjectMapper objectMapper;

  ReportNarrativeService(AiProperties properties, ObjectMapper objectMapper) {
    this.properties = properties;
    this.objectMapper = objectMapper;
  }

  String summarize(ReviewCase reviewCase) {
    List<Map<String, Object>> rules = reviewCase.validations.stream()
        .map(result -> Map.<String, Object>of(
            "ruleId", result.ruleId,
            "status", result.severity.name(),
            "message", result.detail,
            "evidence", result.evidence,
            "ownerAction", result.ownerAction,
            "scoreImpact", result.scoreImpact
        ))
        .toList();
    if (properties.openaiApiKey() == null || properties.openaiApiKey().isBlank()) {
      return fallbackSummary(rules);
    }
    try {
      Map<String, Object> payload = Map.of(
          "model", properties.openaiModel(),
          "input", "다음 JSON은 Java 룰 엔진이 이미 결정한 여신 사전 검토 결과입니다. "
              + "새로운 판단, 대출 가능 여부, 위험 등급, 원문에 없는 사실은 만들지 말고 "
              + "담당자가 확인해야 할 조치 중심으로 4문장 이내 한국어 보고서 초안 문장을 작성하세요. "
              + "AI는 최종 판단자가 아니라 담당자 검토 보조 도구라는 문장을 반드시 포함하세요.\n"
              + objectMapper.writeValueAsString(Map.of(
                  "case", Map.of(
                      "companyName", safe(reviewCase.companyName),
                      "representative", safe(reviewCase.representative),
                      "businessNumber", safe(reviewCase.businessNumber)
                  ),
                  "rules", rules
              )),
          "text", Map.of("format", Map.of("type", "json_schema", "name", "modaly_report_narrative", "strict", true, "schema", Map.of(
              "type", "object",
              "properties", Map.of("summary", Map.of("type", "string")),
              "required", List.of("summary"),
              "additionalProperties", false
          )))
      );
      HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.openai.com/v1/responses"))
          .header("Authorization", "Bearer " + properties.openaiApiKey())
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
          .build();
      HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
      LOG.info("OpenAI report narrative response status={} model={}", response.statusCode(), properties.openaiModel());
      if (response.statusCode() >= 200 && response.statusCode() < 300) {
        String summary = responseText(response.body());
        if (!summary.isBlank()) return summary;
      }
    } catch (Exception error) {
      LOG.warn("OpenAI report narrative request failed model={}: {}", properties.openaiModel(), error.getMessage());
    }
    return fallbackSummary(rules);
  }

  private String responseText(String body) throws IOException {
    JsonNode root = objectMapper.readTree(body);
    JsonNode output = root.path("output");
    if (output.isArray()) {
      for (JsonNode item : output) {
        JsonNode content = item.path("content");
        if (!content.isArray()) continue;
        for (JsonNode part : content) {
          String text = part.path("text").asText("");
          if (text.isBlank()) continue;
          JsonNode parsed = objectMapper.readTree(text);
          return parsed.path("summary").asText("");
        }
      }
    }
    String direct = root.path("output_text").asText("");
    if (direct.isBlank()) return "";
    JsonNode parsed = objectMapper.readTree(direct);
    return parsed.path("summary").asText("");
  }

  private String fallbackSummary(List<Map<String, Object>> rules) {
    long red = rules.stream().filter(rule -> "red".equals(rule.get("status"))).count();
    long yellow = rules.stream().filter(rule -> "yellow".equals(rule.get("status"))).count();
    long green = rules.stream().filter(rule -> "green".equals(rule.get("status"))).count();
    String action = rules.stream()
        .filter(rule -> !"green".equals(rule.get("status")))
        .map(rule -> String.valueOf(rule.get("ownerAction")))
        .filter(value -> !value.isBlank())
        .findFirst()
        .orElse("담당자 원문 대조와 체크리스트 확인이 필요합니다.");
    return "룰 엔진 검증 결과 정상 " + green + "건, 확인 필요 " + yellow + "건, 오류 " + red + "건이 확인되었습니다. "
        + action + " "
        + "본 문장은 룰 엔진 결과를 설명하기 위한 초안이며, AI는 최종 판단자가 아니라 담당자 검토 보조 도구입니다.";
  }

  private String safe(String value) {
    return value == null ? "" : value;
  }
}

@Service
class ReportService {
  static final String DISCLAIMER = "본 문서는 AI 자동 생성 초안이며 담당자의 최종 확인이 필수적으로 수반되어야 합니다.";
  private final ObjectStorageService storage;
  private final ReportNarrativeService narrative;

  ReportService(ObjectStorageService storage, ReportNarrativeService narrative) {
    this.storage = storage;
    this.narrative = narrative;
  }

  List<Artifact> generate(ReviewCase reviewCase) {
    List<Artifact> artifacts = new ArrayList<>();
    String date = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
    String company = sanitize(reviewCase.companyName);
    artifacts.add(store(reviewCase, "word", "여신검토_" + company + "_" + date + ".docx", "Word 보고서 초안", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", word(reviewCase)));
    artifacts.add(store(reviewCase, "excel", "여신검토_" + company + "_" + date + ".xlsx", "Excel 산출표", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", excel(reviewCase)));
    artifacts.add(store(reviewCase, "checklist", "체크리스트_" + company + "_" + date + ".pdf", "오류/누락 체크리스트 PDF", "application/pdf", pdf(reviewCase)));
    return artifacts;
  }

  ArtifactDownload download(Artifact artifact) {
    return new ArtifactDownload(artifact.fileName, artifact.mimeType, new ByteArrayResource(storage.get(artifact.objectKey)));
  }

  private Artifact store(ReviewCase reviewCase, String artifactId, String fileName, String label, String mimeType, byte[] bytes) {
    StoredObject object = storage.put(reviewCase.id.toString() + "/reports", fileName, mimeType, bytes);
    return new Artifact(artifactId, fileName, label, mimeType, object.key());
  }

  private byte[] word(ReviewCase reviewCase) {
    try (XWPFDocument document = new XWPFDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      String summary = narrative.summarize(reviewCase);
      paragraph(document, "여신 사전 검토 자동 보고서", true);
      paragraph(document, DISCLAIMER, false);
      paragraph(document, "보고서 요약", true);
      paragraph(document, summary, false);
      paragraph(document, "기업 기본정보: " + reviewCase.companyName + " / " + reviewCase.representative + " / " + reviewCase.businessNumber, false);
      XWPFTable table = document.createTable();
      row(table.getRow(0), "상태", "룰", "상세", "근거");
      for (ValidationResult result : reviewCase.validations) {
        row(table.createRow(), result.severity.name(), result.title, result.detail, result.evidence);
      }
      paragraph(document, "감사 로그", true);
      reviewCase.auditEvents.stream().sorted(Comparator.comparing(event -> event.createdAt)).forEach(event -> paragraph(document, event.createdAt + " " + event.event + " " + event.detail, false));
      document.write(output);
      return output.toByteArray();
    } catch (IOException error) {
      throw new IllegalStateException("Word 보고서 생성 실패", error);
    }
  }

  private byte[] excel(ReviewCase reviewCase) {
    try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      String summary = narrative.summarize(reviewCase);
      Sheet summarySheet = workbook.createSheet("보고서 요약");
      summarySheet.createRow(0).createCell(0).setCellValue("면책");
      summarySheet.getRow(0).createCell(1).setCellValue(DISCLAIMER);
      summarySheet.createRow(1).createCell(0).setCellValue("요약");
      summarySheet.getRow(1).createCell(1).setCellValue(summary);
      Sheet rules = workbook.createSheet("검증 결과");
      Row header = rules.createRow(0);
      header.createCell(0).setCellValue("상태");
      header.createCell(1).setCellValue("룰");
      header.createCell(2).setCellValue("상세");
      header.createCell(3).setCellValue("근거");
      header.createCell(4).setCellValue("면책");
      int rowIndex = 1;
      for (ValidationResult result : reviewCase.validations) {
        Row row = rules.createRow(rowIndex++);
        row.createCell(0).setCellValue(result.severity.name());
        row.createCell(1).setCellValue(result.title);
        row.createCell(2).setCellValue(result.detail);
        row.createCell(3).setCellValue(result.evidence);
        row.createCell(4).setCellValue(DISCLAIMER);
      }
      Sheet fields = workbook.createSheet("추출 필드");
      Row fieldHeader = fields.createRow(0);
      List.of("파일명", "문서유형", "필드", "값", "신뢰도", "근거", "bbox").forEach(label -> fieldHeader.createCell(fieldHeader.getLastCellNum() < 0 ? 0 : fieldHeader.getLastCellNum()).setCellValue(label));
      int fieldRow = 1;
      for (DocumentFile doc : reviewCase.documents) {
        for (ExtractedField field : doc.fields) {
          Row row = fields.createRow(fieldRow++);
          row.createCell(0).setCellValue(doc.fileName);
          row.createCell(1).setCellValue(doc.documentType);
          row.createCell(2).setCellValue(field.label);
          row.createCell(3).setCellValue(field.effectiveValue());
          row.createCell(4).setCellValue(field.confidence);
          row.createCell(5).setCellValue(field.evidence);
          row.createCell(6).setCellValue(field.bboxRaw);
        }
      }
      Sheet audit = workbook.createSheet("감사 로그");
      Row auditHeader = audit.createRow(0);
      List.of("시각", "이벤트", "담당자", "상세").forEach(label -> auditHeader.createCell(auditHeader.getLastCellNum() < 0 ? 0 : auditHeader.getLastCellNum()).setCellValue(label));
      int auditRow = 1;
      for (AuditEvent event : reviewCase.auditEvents) {
        Row row = audit.createRow(auditRow++);
        row.createCell(0).setCellValue(event.createdAt.toString());
        row.createCell(1).setCellValue(event.event);
        row.createCell(2).setCellValue(event.actor);
        row.createCell(3).setCellValue(event.detail);
      }
      workbook.write(output);
      return output.toByteArray();
    } catch (IOException error) {
      throw new IllegalStateException("Excel 보고서 생성 실패", error);
    }
  }

  private byte[] pdf(ReviewCase reviewCase) {
    try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      String summary = narrative.summarize(reviewCase);
      PDPage page = new PDPage(PDRectangle.A4);
      document.addPage(page);
      PDFont font = loadPdfFont(document);
      try (PDPageContentStream content = new PDPageContentStream(document, page)) {
        content.beginText();
        content.setFont(font, 11);
        content.setLeading(16);
        content.newLineAtOffset(44, 790);
        writeLine(content, "담당자 체크리스트");
        writeLine(content, DISCLAIMER);
        writeLine(content, "보고서 요약");
        writeLine(content, summary);
        writeLine(content, "검토 기업: " + reviewCase.companyName);
        for (ChecklistItem item : reviewCase.checklist) writeLine(content, (item.checked ? "[x] " : "[ ] ") + item.label);
        writeLine(content, "오류 및 주의 항목");
        for (ValidationResult result : reviewCase.validations.stream().filter(v -> v.severity != Severity.green).toList()) {
          writeLine(content, "- [" + result.severity + "] " + result.title + ": " + result.detail);
        }
        writeLine(content, "감사 로그");
        for (AuditEvent event : reviewCase.auditEvents) writeLine(content, event.createdAt + " " + event.event + " " + event.detail);
        content.endText();
      }
      document.save(output);
      return output.toByteArray();
    } catch (Exception error) {
      throw new IllegalStateException("PDF 체크리스트 생성 실패", error);
    }
  }

  private void paragraph(XWPFDocument document, String text, boolean bold) {
    XWPFParagraph paragraph = document.createParagraph();
    XWPFRun run = paragraph.createRun();
    run.setBold(bold);
    run.setText(text);
  }

  private void row(XWPFTableRow row, String... values) {
    for (int i = 0; i < values.length; i++) {
      if (i >= row.getTableCells().size()) row.addNewTableCell();
      row.getCell(i).setText(values[i]);
    }
  }

  private void writeLine(PDPageContentStream content, String text) throws IOException {
    content.showText(text == null ? "" : text);
    content.newLine();
  }

  private PDFont loadPdfFont(PDDocument document) throws IOException {
    for (Path path : List.of(
        Path.of("C:/Windows/Fonts/malgun.ttf"),
        Path.of("/usr/share/fonts/truetype/nanum/NanumGothic.ttf"),
        Path.of("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf")
    )) {
      if (Files.exists(path)) return PDType0Font.load(document, path.toFile());
    }
    return new PDType1Font(Standard14Fonts.FontName.HELVETICA);
  }

  private String sanitize(String value) {
    return Normalizer.normalize(value == null ? "검토_기업" : value, Normalizer.Form.NFC).replaceAll("[^\\p{L}\\p{N}._-]+", "_").replaceAll("^_+|_+$", "");
  }
}

@Service
class ReviewMapper {
  ReviewResponse toResponse(ReviewCase review) {
    return new ReviewResponse(
        review.id,
        review.stage.name(),
        review.reportStatus.name(),
        review.organization.plan,
        review.piiRedactionCount,
        new CaseInfoResponse(review.companyName, review.representative, review.businessNumber, review.loanPurpose, review.ownerName),
        review.documents.stream().map(this::document).toList(),
        review.validations.stream().map(this::rule).toList(),
        review.checklist.stream().map(item -> new ChecklistResponse(item.id, item.label, item.checked)).toList(),
        review.auditEvents.stream().sorted(Comparator.comparing((AuditEvent event) -> event.createdAt).reversed()).map(this::audit).toList(),
        review.artifacts.stream().map(artifact -> new ArtifactResponse(artifact.id, artifact.artifactId, artifact.fileName, artifact.label, artifact.mimeType, artifact.createdAt)).toList()
    );
  }

  private DocumentResponse document(DocumentFile document) {
    String sourceUrl = document.reviewCase == null || !document.sourceSafe ? null : "/api/reviews/" + document.reviewCase.id + "/documents/" + document.id + "/source";
    String sourceUnavailableReason = document.sourceSafe ? "" : "서버가 원본 문서의 PII 비식별 안전성을 확인하지 못해 원본 미리보기를 차단했습니다.";
    return new DocumentResponse(document.id, document.documentType, document.fileName, document.mimeType, sourceUrl, document.sourceSafe, sourceUnavailableReason, document.label, document.confidence, document.status, document.severity.name(), document.previewText, document.fields.stream().map(this::field).toList());
  }

  private FieldResponse field(ExtractedField field) {
    return new FieldResponse(field.id, field.label, field.effectiveValue(), field.canonicalValue(), field.evidence, field.confidence, field.bboxRaw, field.severity.name(), field.pageNumber, field.bboxX, field.bboxY, field.bboxWidth, field.bboxHeight, field.sourceText, field.bboxSource, field.needsHumanReview || field.severity != Severity.green || !field.hasUsableBbox(), field.editedBy, field.editedAt);
  }

  private RuleResponse rule(ValidationResult result) {
    return new RuleResponse(result.ruleId, result.severity.name(), result.title, result.detail, result.evidence, result.ownerAction, result.scoreImpact);
  }

  private AuditResponse audit(AuditEvent event) {
    return new AuditResponse(event.id, event.createdAt.toString(), event.event, event.actor, event.detail);
  }
}

@Service
class ReviewStatusCache {
  private final StringRedisTemplate redisTemplate;
  private final boolean enabled;
  private final Map<UUID, ReviewStage> localStages = new ConcurrentHashMap<>();

  ReviewStatusCache(StringRedisTemplate redisTemplate, QueueProperties queueProperties) {
    this.redisTemplate = redisTemplate;
    this.enabled = queueProperties.rabbitmqEnabled();
  }

  void put(UUID reviewId, ReviewStage stage) {
    localStages.put(reviewId, stage);
    if (enabled) {
      try {
        redisTemplate.opsForValue().set(key(reviewId), stage.name(), Duration.ofHours(6));
      } catch (Exception ignored) {
      }
    }
  }

  Optional<ReviewStage> get(UUID reviewId) {
    if (enabled) {
      try {
        String value = redisTemplate.opsForValue().get(key(reviewId));
        if (value != null && !value.isBlank()) return Optional.of(ReviewStage.valueOf(value));
      } catch (Exception ignored) {
      }
    }
    return Optional.ofNullable(localStages.get(reviewId));
  }

  private String key(UUID reviewId) {
    return "review:" + reviewId + ":stage";
  }
}

@Service
class ReviewService {
  private final OrganizationRepository organizations;
  private final ReviewCaseRepository reviews;
  private final DocumentFileRepository documents;
  private final ExtractedFieldRepository fields;
  private final ChecklistItemRepository checklistItems;
  private final ArtifactRepository artifacts;
  private final UsageCounterRepository usageCounters;
  private final UsageEventRepository usageEvents;
  private final ObjectStorageService storage;
  private final DocumentExtractionService extraction;
  private final RuleEngineService rules;
  private final ReportService reports;
  private final ReviewMapper mapper;
  private final NormalizationService normalization;
  private final QualityService quality;
  private final PiiDetectionService piiDetection;
  private final RabbitTemplate rabbitTemplate;
  private final QueueProperties queueProperties;
  private final ReviewStatusCache statusCache;
  private final ApplicationEventPublisher events;

  ReviewService(OrganizationRepository organizations, ReviewCaseRepository reviews, DocumentFileRepository documents, ExtractedFieldRepository fields, ChecklistItemRepository checklistItems, ArtifactRepository artifacts, UsageCounterRepository usageCounters, UsageEventRepository usageEvents, ObjectStorageService storage, DocumentExtractionService extraction, RuleEngineService rules, ReportService reports, ReviewMapper mapper, NormalizationService normalization, QualityService quality, PiiDetectionService piiDetection, RabbitTemplate rabbitTemplate, QueueProperties queueProperties, ReviewStatusCache statusCache, ApplicationEventPublisher events) {
    this.organizations = organizations;
    this.reviews = reviews;
    this.documents = documents;
    this.fields = fields;
    this.checklistItems = checklistItems;
    this.artifacts = artifacts;
    this.usageCounters = usageCounters;
    this.usageEvents = usageEvents;
    this.storage = storage;
    this.extraction = extraction;
    this.rules = rules;
    this.reports = reports;
    this.mapper = mapper;
    this.normalization = normalization;
    this.quality = quality;
    this.piiDetection = piiDetection;
    this.rabbitTemplate = rabbitTemplate;
    this.queueProperties = queueProperties;
    this.statusCache = statusCache;
    this.events = events;
  }

  @Transactional
  ReviewResponse createFromUpload(List<MultipartFile> files, int redactionCount, String caseMemo, List<String> documentTypes) {
    return createFromUploadForOrganization(defaultOrganization(), files, redactionCount, caseMemo, documentTypes, "");
  }

  @Transactional
  ReviewResponse createFromUploadForOrganization(Organization organization, List<MultipartFile> files, int redactionCount, String caseMemo, List<String> documentTypes, String apiRequestId) {
    if (files == null || files.isEmpty()) throw new IllegalArgumentException("업로드할 파일을 선택해 주세요.");
    ReviewCase review = new ReviewCase(organization);
    setStage(review, ReviewStage.UPLOADED);
    review.piiRedactionCount = redactionCount;
    review.apiRequestId = apiRequestId == null ? "" : apiRequestId;
    if (caseMemo != null && !caseMemo.isBlank()) {
      review.loanPurpose = caseMemo.trim();
    }
    appendUploadedDocuments(review, files, documentTypes);
    setStage(review, ReviewStage.MASKED);
    review.addAudit("업로드", "담당자", files.size() + "개 파일 업로드, " + review.piiRedactionCount + "개 PII 마스킹/감지");
    incrementUsage(review.organization, review, apiRequestId);
    ReviewCase saved = reviews.save(review);
    recordUsageEvent(saved.organization, saved, "review_upload", 1, apiRequestId);
    requestAnalysisAfterCommit(saved.id);
    return mapper.toResponse(saved);
  }

  @Transactional
  ReviewResponse addDocumentsForOrganization(Organization organization, UUID reviewId, List<MultipartFile> files, int redactionCount, String caseMemo, List<String> documentTypes) {
    if (files == null || files.isEmpty()) throw new IllegalArgumentException("업로드할 파일을 선택해 주세요.");
    ReviewCase review = detailedForOrganization(reviewId, organization);
    review.piiRedactionCount += Math.max(0, redactionCount);
    if (caseMemo != null && !caseMemo.isBlank()) {
      review.loanPurpose = caseMemo.trim();
    }
    setStage(review, ReviewStage.UPLOADED);
    appendUploadedDocuments(review, files, documentTypes);
    setStage(review, ReviewStage.MASKED);
    review.addAudit("문서 추가", "담당자", files.size() + "개 문서를 기존 검토 패키지에 추가");
    recordUsageEvent(review.organization, review, "document_add", files.size(), review.apiRequestId);
    requestAnalysisAfterCommit(review.id);
    return mapper.toResponse(review);
  }

  private void appendUploadedDocuments(ReviewCase review, List<MultipartFile> files, List<String> documentTypes) {
    for (MultipartFile file : files) {
      int fileIndex = review.documents.size();
      String originalName = Optional.ofNullable(file.getOriginalFilename()).filter(name -> !name.isBlank()).orElse("upload");
      if (!isSupportedReviewFile(file, originalName)) {
        throw new IllegalArgumentException("검토 문서는 PDF 또는 이미지 파일만 업로드할 수 있습니다: " + originalName);
      }
      try {
        byte[] bytes = file.getBytes();
        String sniffed = new String(bytes, 0, Math.min(bytes.length, 2000), StandardCharsets.UTF_8);
        int uploadPiiCount = piiDetection.count(sniffed);
        review.piiRedactionCount += uploadPiiCount;
        StoredObject object = storage.put(review.id.toString() + "/uploads", originalName, file.getContentType(), bytes);
        String requestedType = requestedDocumentType(documentTypes, fileIndex);
        String initialType = requestedType.isBlank() ? "AI 자동 판별" : requestedType;
        review.addDocument(new DocumentFile(initialType, initialType, originalName, object.key(), file.getContentType(), file.getSize(), 0, "분석 대기", Severity.yellow, ""));
        DocumentFile uploadedDocument = review.documents.get(review.documents.size() - 1);
        uploadedDocument.serverPiiDetectionCount = uploadPiiCount;
        uploadedDocument.sourceSafe = false;
      } catch (IOException error) {
        throw new IllegalArgumentException(originalName + " 파일을 읽을 수 없습니다.");
      }
    }
  }

  @Transactional(readOnly = true)
  List<ReviewResponse> list() {
    return reviews.findAll().stream()
        .sorted(Comparator.comparing((ReviewCase review) -> review.createdAt == null ? OffsetDateTime.MIN : review.createdAt).reversed())
        .limit(20)
        .map(mapper::toResponse)
        .toList();
  }

  @Transactional(readOnly = true)
  List<ReviewResponse> listForOrganization(Organization organization) {
    return reviews.findByOrganizationOrderByCreatedAtDesc(organization).stream()
        .limit(100)
        .map(mapper::toResponse)
        .toList();
  }

  @Transactional(readOnly = true)
  ReviewResponse get(UUID id) {
    ReviewCase review = detailed(id);
    ReviewResponse response = mapper.toResponse(review);
    return statusCache.get(id)
        .filter(stage -> stage.ordinal() > review.stage.ordinal())
        .map(stage -> withStage(response, stage.name()))
        .orElse(response);
  }

  @Transactional(readOnly = true)
  ReviewResponse getForOrganization(UUID id, Organization organization) {
    ReviewCase review = detailedForOrganization(id, organization);
    ReviewResponse response = mapper.toResponse(review);
    return statusCache.get(id)
        .filter(stage -> stage.ordinal() > review.stage.ordinal())
        .map(stage -> withStage(response, stage.name()))
        .orElse(response);
  }

  @Transactional(readOnly = true)
  QualityResponse quality(UUID id) {
    return quality.assess(detailed(id));
  }

  @Transactional(readOnly = true)
  QualityResponse qualityForOrganization(UUID id, Organization organization) {
    return quality.assess(detailedForOrganization(id, organization));
  }

  @Transactional
  ReviewResponse runAnalysis(UUID reviewId) {
    ReviewCase review = detailed(reviewId);
    setStage(review, ReviewStage.OCR_RUNNING);
    review.validations.clear();
    review.checklist.clear();
    review.artifacts.clear();

    for (DocumentFile document : review.documents) {
      byte[] bytes = storage.get(document.objectKey);
      String documentTypeHint = document.documentType.equals("AI 자동 판별") || document.documentType.equals("분석 대기") ? "" : document.documentType;
      DocumentFile analyzed = extraction.analyze(document.fileName, document.objectKey, document.mimeType, document.fileSize, bytes, documentTypeHint, review.loanPurpose);
      document.documentType = analyzed.documentType;
      document.label = analyzed.label;
      document.confidence = analyzed.confidence;
      document.status = analyzed.status;
      document.severity = analyzed.severity;
      document.previewText = analyzed.previewText;
      int additionalPiiDetections = Math.max(0, analyzed.serverPiiDetectionCount - document.serverPiiDetectionCount);
      review.piiRedactionCount += additionalPiiDetections;
      document.serverPiiDetectionCount = analyzed.serverPiiDetectionCount;
      document.sourceSafe = analyzed.sourceSafe;
      if (!document.sourceSafe) {
        storage.delete(document.objectKey);
        review.addAudit("원본 삭제", "시스템", document.fileName + " 원본은 PII 비식별 안전성을 확인하지 못해 저장소에서 삭제했습니다.");
      }
      document.fields.clear();
      analyzed.fields.forEach(document::addField);
    }

    setStage(review, ReviewStage.STRUCTURED);
    inferCase(review);
    rules.evaluate(review.documents).forEach(review::addValidation);
    defaultChecklist(review).forEach(review::addChecklist);
    review.addAudit("분류/OCR", "AI 보조", "담당자 힌트와 OpenAI 분류를 반영한 문서 분류 및 필드 구조화 완료");
    review.addAudit("정합성 검증", "룰 엔진", "문서 유형별 결정론적 룰 실행 완료");
    recordUsageEvent(review.organization, review, "ocr_pipeline", review.documents.size(), review.apiRequestId);
    setStage(review, ReviewStage.VERIFIED);
    return mapper.toResponse(review);
  }

  @Transactional
  ReviewResponse relabel(UUID reviewId, UUID documentId, String label) {
    ReviewCase review = detailed(reviewId);
    DocumentFile document = review.documents.stream().filter(doc -> doc.id.equals(documentId)).findFirst().orElseThrow(() -> new IllegalArgumentException("문서를 찾을 수 없습니다."));
    document.label = label;
    document.documentType = label.equals("재무제표 2개년") ? "재무제표 최근 2개년" : label;
    document.status = "확인 필요";
    document.severity = Severity.yellow;
    review.validations.clear();
    rules.evaluate(review.documents).forEach(review::addValidation);
    review.addAudit("분류 변경", "담당자", document.fileName + " 문서 유형을 " + label + "(으)로 변경");
    return mapper.toResponse(review);
  }

  @Transactional
  ReviewResponse updateField(UUID reviewId, UUID fieldId, String value) {
    ReviewCase review = detailed(reviewId);
    ExtractedField field = review.documents.stream().flatMap(doc -> doc.fields.stream()).filter(candidate -> candidate.id.equals(fieldId)).findFirst().orElseThrow(() -> new IllegalArgumentException("필드를 찾을 수 없습니다."));
    String before = field.effectiveValue();
    field.editedValue = value;
    field.editedBy = "담당자";
    field.editedAt = OffsetDateTime.now();
    field.confidence = 100;
    field.severity = Severity.green;
    normalization.apply(field);
    review.validations.clear();
    rules.evaluate(review.documents).forEach(review::addValidation);
    review.addAudit("필드 수정", "담당자", field.label + ": \"" + before + "\" → \"" + value + "\"");
    return mapper.toResponse(review);
  }

  @Transactional
  ReviewResponse updateChecklist(UUID reviewId, UUID checklistId, boolean checked) {
    ReviewCase review = detailed(reviewId);
    ChecklistItem item = review.checklist.stream().filter(candidate -> candidate.id.equals(checklistId)).findFirst().orElseThrow(() -> new IllegalArgumentException("체크리스트 항목을 찾을 수 없습니다."));
    item.checked = checked;
    review.addAudit("체크리스트", "담당자", item.label + ": " + (checked ? "완료" : "미완료"));
    return mapper.toResponse(review);
  }

  @Transactional
  ReviewResponse generateReports(UUID reviewId) {
    if (asyncProcessingEnabled()) {
      ReviewCase pendingReview = detailed(reviewId);
      pendingReview.reportStatus = ReportStatus.generating;
      pendingReview.addAudit("보고서 생성 요청", "담당자", "Word/Excel/PDF 산출물 생성을 비동기 작업으로 등록");
      requestReportGenerationAfterCommit(pendingReview.id);
      return mapper.toResponse(pendingReview);
    }
    if (queueProperties.rabbitmqEnabled()) {
      ReviewCase review = detailed(reviewId);
      review.reportStatus = ReportStatus.generating;
      review.addAudit("보고서 생성 요청", "담당자", "Word/Excel/PDF 산출물 생성을 큐에 등록");
      enqueueAfterCommit("report.generation", review.id);
      return mapper.toResponse(review);
    }
    return runReportGeneration(reviewId);
  }

  @Transactional
  ReviewResponse runReportGeneration(UUID reviewId) {
    ReviewCase review = detailed(reviewId);
    review.reportStatus = ReportStatus.generating;
    setStage(review, ReviewStage.REPORT_READY);
    review.artifacts.clear();
    reports.generate(review).forEach(review::addArtifact);
    review.reportStatus = ReportStatus.done;
    review.addAudit("보고서 생성", "시스템", "Word/Excel 초안 및 체크리스트 PDF 생성");
    recordUsageEvent(review.organization, review, "report_generation", Math.max(1, review.artifacts.size()), review.apiRequestId);
    return mapper.toResponse(review);
  }

  @Transactional
  ArtifactDownload download(UUID reviewId, String artifactId) {
    ReviewCase review = detailed(reviewId);
    if (review.organization.plan == PlanType.FREE) throw new SecurityException("Free Plan은 파일 다운로드를 사용할 수 없습니다.");
    if (review.approvalStatus != ApprovalStatus.approved) {
      throw new SecurityException("담당자 최종 승인 전에는 보고서 다운로드를 사용할 수 없습니다.");
    }
    Artifact artifact = review.artifacts.stream()
        .filter(candidate -> candidate.artifactId.equals(artifactId) || candidate.id.toString().equals(artifactId))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("다운로드 파일을 찾을 수 없습니다."));
    review.addAudit("다운로드", "담당자", artifact.fileName + " 다운로드");
    incrementDownload(review.organization, review, review.apiRequestId);
    return reports.download(artifact);
  }

  @Transactional(readOnly = true)
  ArtifactDownload downloadDocumentSource(UUID reviewId, UUID documentId) {
    ReviewCase review = detailed(reviewId);
    DocumentFile document = review.documents.stream()
        .filter(candidate -> candidate.id.equals(documentId))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("원본 문서를 찾을 수 없습니다."));
    if (!document.sourceSafe) {
      throw new SecurityException("서버가 원본 문서의 PII 비식별 안전성을 확인하지 못해 원본 미리보기를 차단했습니다.");
    }
    byte[] bytes = storage.get(document.objectKey);
    String mimeType = document.mimeType == null || document.mimeType.isBlank() ? MediaType.APPLICATION_OCTET_STREAM_VALUE : document.mimeType;
    return new ArtifactDownload(document.fileName, mimeType, new ByteArrayResource(bytes));
  }

  private ReviewCase detailed(UUID id) {
    return reviews.findDetailedById(id).orElseThrow(() -> new IllegalArgumentException("검토 건을 찾을 수 없습니다."));
  }

  private ReviewCase detailedForOrganization(UUID id, Organization organization) {
    return reviews.findDetailedByIdAndOrganization(id, organization).orElseThrow(() -> new IllegalArgumentException("검토 건을 찾을 수 없습니다."));
  }

  private boolean isSupportedReviewFile(MultipartFile file, String fileName) {
    String lower = fileName.toLowerCase(Locale.ROOT);
    String mimeType = Optional.ofNullable(file.getContentType()).orElse("").toLowerCase(Locale.ROOT);
    return "application/pdf".equals(mimeType)
        || mimeType.startsWith("image/")
        || lower.matches(".*\\.(pdf|png|jpe?g|webp|bmp)$");
  }

  private String requestedDocumentType(List<String> documentTypes, int index) {
    if (documentTypes == null || index >= documentTypes.size()) return "";
    String type = Optional.ofNullable(documentTypes.get(index)).orElse("").trim();
    if (type.isBlank() || type.equals("AI 자동 판별")) return "";
    if (type.equals("재무제표 2개년")) return "재무제표 최근 2개년";
    if (type.equals("미분류")) return "미분류/미지원";
    return type;
  }

  private void setStage(ReviewCase review, ReviewStage stage) {
    review.stage = stage;
    if (stage == ReviewStage.OCR_RUNNING) {
      statusCache.put(review.id, stage);
    } else {
      cacheStageAfterCommit(review.id, stage);
    }
  }

  private void cacheStageAfterCommit(UUID reviewId, ReviewStage stage) {
    Runnable cache = () -> statusCache.put(reviewId, stage);
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCommit() {
          cache.run();
        }
      });
    } else {
      cache.run();
    }
  }

  private void enqueueAfterCommit(String queue, UUID reviewId) {
    Runnable send = () -> rabbitTemplate.convertAndSend(queue, reviewId.toString());
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCommit() {
          send.run();
        }
      });
    } else {
      send.run();
    }
  }

  private void requestAnalysisAfterCommit(UUID reviewId) {
    if (queueProperties.rabbitmqEnabled()) {
      enqueueAfterCommit("review.analysis", reviewId);
      return;
    }
    publishAfterCommit(new ReviewAnalysisRequested(reviewId));
  }

  private void requestReportGenerationAfterCommit(UUID reviewId) {
    if (queueProperties.rabbitmqEnabled()) {
      enqueueAfterCommit("report.generation", reviewId);
      return;
    }
    publishAfterCommit(new ReportGenerationRequested(reviewId));
  }

  private void publishAfterCommit(Object event) {
    Runnable publish = () -> events.publishEvent(event);
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCommit() {
          publish.run();
        }
      });
    } else {
      publish.run();
    }
  }

  private boolean asyncProcessingEnabled() {
    return true;
  }

  private ReviewResponse withStage(ReviewResponse response, String stage) {
    return new ReviewResponse(
        response.id(),
        stage,
        response.reportStatus(),
        response.plan(),
        response.piiRedactionCount(),
        response.caseInfo(),
        response.documents(),
        response.rules(),
        response.checklist(),
        response.auditEvents(),
        response.artifacts()
    );
  }

  private Organization defaultOrganization() {
    return organizations.findAll().stream().findFirst().orElseGet(() -> organizations.save(new Organization("Modaly Demo Organization", PlanType.BUSINESS)));
  }

  private void incrementUsage(Organization organization, ReviewCase review, String apiRequestId) {
    String month = YearMonth.now().toString();
    UsageCounter counter = usageCounters.findByOrganizationAndYearMonth(organization, month).orElseGet(() -> new UsageCounter(organization, month));
    if (organization.plan == PlanType.FREE && counter.reviewCount >= 3) throw new SecurityException("Free Plan은 월 3건까지만 검토할 수 있습니다.");
    counter.reviewCount++;
    usageCounters.save(counter);
  }

  private void incrementDownload(Organization organization, ReviewCase review, String apiRequestId) {
    String month = YearMonth.now().toString();
    UsageCounter counter = usageCounters.findByOrganizationAndYearMonth(organization, month).orElseGet(() -> new UsageCounter(organization, month));
    counter.downloadCount++;
    usageCounters.save(counter);
    recordUsageEvent(organization, review, "artifact_download", 1, apiRequestId);
  }

  private void recordUsageEvent(Organization organization, ReviewCase review, String eventType, int quantity, String apiRequestId) {
    if (usageEvents == null || organization == null) return;
    usageEvents.save(new UsageEvent(organization, review, eventType, Math.max(1, quantity), apiRequestId == null ? "" : apiRequestId));
  }

  private void inferCase(ReviewCase review) {
    DocumentFile business = review.documents.stream().filter(doc -> doc.documentType.equals("사업자등록증")).findFirst().orElse(null);
    review.companyName = value(business, "상호", "검토 기업");
    review.representative = value(business, "대표자명", "미확인");
    review.businessNumber = value(business, "사업자번호", "미확인");
  }

  private String value(DocumentFile document, String label, String fallback) {
    if (document == null) return fallback;
    return document.fields.stream().filter(field -> field.label.equals(label)).map(ExtractedField::effectiveValue).filter(value -> !value.equals("미확인")).findFirst().orElse(fallback);
  }

  private List<ChecklistItem> defaultChecklist(ReviewCase review) {
    return List.of(
        new ChecklistItem(review, "빨강 항목 재확인 완료", false),
        new ChecklistItem(review, "지방세 납세증명서 재발급 요청 완료", false),
        new ChecklistItem(review, "사업자번호 불일치 원인 확인 완료", false),
        new ChecklistItem(review, "유효기간 현재일 기준 재검증 완료", false),
        new ChecklistItem(review, "재무 경고 항목 검토 의견 기재 완료", false),
        new ChecklistItem(review, "주요 필드 원문 근거 링크 최종 확인", true)
    );
  }

}

@Service
@ConditionalOnProperty(prefix = "modaly.queue", name = "provider", havingValue = "inline", matchIfMissing = true)
class InlineReviewTaskListener {
  private static final Logger LOG = LoggerFactory.getLogger(InlineReviewTaskListener.class);
  private final ReviewService reviews;

  InlineReviewTaskListener(ReviewService reviews) {
    this.reviews = reviews;
  }

  @EventListener
  void analyze(ReviewAnalysisRequested event) {
    CompletableFuture.runAsync(() -> {
      try {
        reviews.runAnalysis(event.reviewId());
      } catch (Exception error) {
        LOG.error("Inline review analysis failed reviewId={}", event.reviewId(), error);
      }
    });
  }

  @EventListener
  void generateReport(ReportGenerationRequested event) {
    CompletableFuture.runAsync(() -> {
      try {
        reviews.runReportGeneration(event.reviewId());
      } catch (Exception error) {
        LOG.error("Inline report generation failed reviewId={}", event.reviewId(), error);
      }
    });
  }
}

@Service
@ConditionalOnProperty(prefix = "modaly.queue", name = "provider", havingValue = "rabbitmq")
class ReviewQueueListener {
  private final ReviewService reviews;

  ReviewQueueListener(ReviewService reviews) {
    this.reviews = reviews;
  }

  @RabbitListener(queues = "review.analysis")
  void analyze(String reviewId) {
    reviews.runAnalysis(UUID.fromString(reviewId));
  }

  @RabbitListener(queues = "report.generation")
  void generateReport(String reviewId) {
    reviews.runReportGeneration(UUID.fromString(reviewId));
  }
}

@Service
class RetentionCleanupJob {
  private final ReviewCaseRepository reviews;
  private final ObjectStorageService storage;
  private final RetentionProperties properties;

  RetentionCleanupJob(ReviewCaseRepository reviews, ObjectStorageService storage, RetentionProperties properties) {
    this.reviews = reviews;
    this.storage = storage;
    this.properties = properties;
  }

  @Scheduled(cron = "0 15 3 * * *")
  @Transactional
  void deleteExpiredObjects() {
    OffsetDateTime cutoff = OffsetDateTime.now().minusDays(Math.max(1, properties.dataRetentionDays()));
    for (ReviewCase review : reviews.findAll()) {
      if (review.createdAt.isBefore(cutoff)) {
        review.documents.forEach(document -> storage.delete(document.objectKey));
        review.artifacts.forEach(artifact -> storage.delete(artifact.objectKey));
        reviews.delete(review);
      }
    }
  }
}
