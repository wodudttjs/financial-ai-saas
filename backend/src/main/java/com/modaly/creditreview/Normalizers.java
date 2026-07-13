package com.modaly.creditreview;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

record NormalizedValue(String original, String normalized, int confidence, Severity severity) {}

interface ValueNormalizer {
  Optional<NormalizedValue> normalize(String label, String value, int confidence);
}

@Service
class NormalizationService {
  private final List<ValueNormalizer> normalizers = List.of(
      new BusinessNumberNormalizer(),
      new DateValueNormalizer(),
      new MoneyValueNormalizer(),
      new NameValueNormalizer(),
      new AddressValueNormalizer()
  );

  void apply(ExtractedField field) {
    if (field == null) return;
    String value = field.effectiveValue();
    if (value == null || value.isBlank()) return;
    for (ValueNormalizer normalizer : normalizers) {
      Optional<NormalizedValue> normalized = normalizer.normalize(field.label, value, field.confidence);
      if (normalized.isPresent()) {
        NormalizedValue result = normalized.get();
        field.normalizedValue = result.normalized();
        field.confidence = Math.max(field.confidence, result.confidence());
        if (field.editedValue == null || field.editedValue.isBlank()) field.severity = result.severity();
        return;
      }
    }
    field.normalizedValue = value.trim();
  }

  String businessNumber(String value) {
    return new BusinessNumberNormalizer().canonical(value);
  }

  String name(String value) {
    return new NameValueNormalizer().canonical(value);
  }

  String date(String value) {
    return new DateValueNormalizer().canonical(value);
  }

  double percent(String value) {
    if (value == null) return Double.NaN;
    Matcher matcher = Pattern.compile("-?\\d+(?:\\.\\d+)?").matcher(value.replace(",", ""));
    if (!matcher.find()) return Double.NaN;
    try {
      return Double.parseDouble(matcher.group());
    } catch (NumberFormatException ignored) {
      return Double.NaN;
    }
  }

  String address(String value) {
    return new AddressValueNormalizer().canonical(value);
  }

  int addressSimilarity(String left, String right) {
    String a = address(left);
    String b = address(right);
    if (a.isBlank() || b.isBlank()) return 0;
    if (a.equals(b)) return 100;
    int max = Math.max(a.length(), b.length());
    if (max == 0) return 100;
    int distance = levenshtein(a, b);
    return Math.max(0, Math.min(100, (int) Math.round((1d - (double) distance / max) * 100)));
  }

  private int levenshtein(String a, String b) {
    int[] previous = new int[b.length() + 1];
    int[] current = new int[b.length() + 1];
    for (int j = 0; j <= b.length(); j++) previous[j] = j;
    for (int i = 1; i <= a.length(); i++) {
      current[0] = i;
      for (int j = 1; j <= b.length(); j++) {
        int substitution = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
        current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + substitution);
      }
      int[] swap = previous;
      previous = current;
      current = swap;
    }
    return previous[b.length()];
  }
}

class BusinessNumberNormalizer implements ValueNormalizer {
  private static final Pattern BUSINESS_NUMBER = Pattern.compile("(\\d{3})[-\\s]?(\\d{2})[-\\s]?(\\d{5})");

  @Override
  public Optional<NormalizedValue> normalize(String label, String value, int confidence) {
    String canonical = canonical(value);
    if (canonical.isBlank()) return Optional.empty();
    return Optional.of(new NormalizedValue(value, canonical, Math.max(confidence, 92), Severity.green));
  }

  String canonical(String value) {
    if (value == null) return "";
    Matcher matcher = BUSINESS_NUMBER.matcher(value);
    if (!matcher.find()) return "";
    return matcher.group(1) + "-" + matcher.group(2) + "-" + matcher.group(3);
  }
}

class NameValueNormalizer implements ValueNormalizer {
  @Override
  public Optional<NormalizedValue> normalize(String label, String value, int confidence) {
    String key = NormalizerText.safe(label);
    if (!key.contains("name") && !key.contains("representative") && !key.contains("owner")) return Optional.empty();
    String canonical = canonical(value);
    if (canonical.isBlank()) return Optional.empty();
    return Optional.of(new NormalizedValue(value, canonical, confidence, confidence >= 85 ? Severity.green : Severity.yellow));
  }

  String canonical(String value) {
    if (value == null) return "";
    return value.replaceAll("[^\\p{L}A-Za-z]", "").trim();
  }
}

class AddressValueNormalizer implements ValueNormalizer {
  private static final Pattern ADDRESS_HINT = Pattern.compile("(road|street|city|province|address|[0-9]+\\s*(?:gil|ro|dong|gu))", Pattern.CASE_INSENSITIVE);

  @Override
  public Optional<NormalizedValue> normalize(String label, String value, int confidence) {
    String key = NormalizerText.safe(label);
    if (!key.contains("address") && !ADDRESS_HINT.matcher(value == null ? "" : value).find()) return Optional.empty();
    String canonical = canonical(value);
    if (canonical.isBlank()) return Optional.empty();
    return Optional.of(new NormalizedValue(value, canonical, confidence, confidence >= 80 ? Severity.green : Severity.yellow));
  }

  String canonical(String value) {
    if (value == null) return "";
    return value
        .toLowerCase(Locale.ROOT)
        .replaceAll("\\([^)]*\\)", "")
        .replaceAll("\\[[^]]*]", "")
        .replace("metropolitan", "")
        .replace("special", "")
        .replace("province", "")
        .replace("city", "")
        .replaceAll("[\\s,._\\-]+", "")
        .trim();
  }
}

class DateValueNormalizer implements ValueNormalizer {
  private static final List<DateTimeFormatter> FORMATTERS = List.of(
      DateTimeFormatter.ISO_LOCAL_DATE,
      DateTimeFormatter.ofPattern("yyyy.MM.dd"),
      DateTimeFormatter.ofPattern("yyyy/MM/dd"),
      DateTimeFormatter.ofPattern("yyyyMMdd")
  );

  @Override
  public Optional<NormalizedValue> normalize(String label, String value, int confidence) {
    String canonical = canonical(value);
    if (canonical.isBlank()) return Optional.empty();
    return Optional.of(new NormalizedValue(value, canonical, Math.max(confidence, 86), Severity.green));
  }

  String canonical(String value) {
    if (value == null) return "";
    String trimmed = value.trim();
    for (DateTimeFormatter formatter : FORMATTERS) {
      try {
        return LocalDate.parse(trimmed.substring(0, Math.min(trimmed.length(), formatter == DateTimeFormatter.ISO_LOCAL_DATE ? 10 : trimmed.length())), formatter).toString();
      } catch (Exception ignored) {
      }
    }
    Matcher koreanDate = Pattern.compile("(20\\d{2})\\D{0,4}(\\d{1,2})\\D{0,4}(\\d{1,2})").matcher(trimmed);
    if (!koreanDate.find()) return "";
    try {
      return LocalDate.of(
          Integer.parseInt(koreanDate.group(1)),
          Integer.parseInt(koreanDate.group(2)),
          Integer.parseInt(koreanDate.group(3))
      ).toString();
    } catch (Exception ignored) {
      return "";
    }
  }
}

class MoneyValueNormalizer implements ValueNormalizer {
  @Override
  public Optional<NormalizedValue> normalize(String label, String value, int confidence) {
    String key = NormalizerText.safe(label);
    String source = value == null ? "" : value;
    if (!key.contains("amount") && !key.contains("money") && !key.contains("sales") && !key.contains("revenue") && !source.matches(".*\\d.*(won|krw|,).*")) {
      return Optional.empty();
    }
    String canonical = canonical(source);
    if (canonical.isBlank()) return Optional.empty();
    return Optional.of(new NormalizedValue(value, canonical, confidence, confidence >= 80 ? Severity.green : Severity.yellow));
  }

  String canonical(String value) {
    if (value == null) return "";
    Matcher matcher = Pattern.compile("-?\\d+(?:,\\d{3})*(?:\\.\\d+)?|-?\\d+(?:\\.\\d+)?").matcher(value);
    if (!matcher.find()) return "";
    BigDecimal amount = new BigDecimal(matcher.group().replace(",", ""));
    String lower = value.toLowerCase(Locale.ROOT);
    if (lower.contains("billion")) amount = amount.multiply(BigDecimal.valueOf(1_000_000_000L));
    if (lower.contains("million")) amount = amount.multiply(BigDecimal.valueOf(1_000_000L));
    if (lower.contains("thousand")) amount = amount.multiply(BigDecimal.valueOf(1_000L));
    return amount.setScale(0, RoundingMode.HALF_UP).toPlainString();
  }
}

class FieldAlias {
  static List<String> compactTokens(String value) {
    if (value == null || value.isBlank()) return List.of();
    String compact = value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    if (compact.isBlank()) return List.of();
    List<String> tokens = new ArrayList<>(List.of(compact.split("\\s+")));
    tokens.sort(Comparator.naturalOrder());
    return tokens;
  }
}

class NormalizerText {
  static String safe(String value) {
    return value == null ? "" : value.toLowerCase(Locale.ROOT);
  }
}
