package com.modaly.creditreview;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.NotBlank;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Queue;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.stereotype.Component;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.filter.OncePerRequestFilter;

@ConfigurationProperties(prefix = "modaly.security")
record SecurityProperties(
    @NotBlank String jwtSecret,
    @NotBlank String defaultAdminEmail,
    @NotBlank String defaultAdminPassword,
    boolean authRequired,
    List<String> allowedOrigins
) {}

@ConfigurationProperties(prefix = "modaly.storage")
record StorageProperties(
    String provider,
    String localRoot,
    String minioEndpoint,
    String minioAccessKey,
    String minioSecretKey,
    String bucket
) {}

@ConfigurationProperties(prefix = "modaly.ai")
record AiProperties(
    String openaiApiKey,
    String openaiModel,
    String ocrProvider,
    String upstageApiKey,
    String upstageOcrUrl,
    String clovaOcrUrl,
    String clovaOcrSecret
) {}

@ConfigurationProperties(prefix = "modaly.retention")
record RetentionProperties(int dataRetentionDays) {}

@ConfigurationProperties(prefix = "modaly.queue")
record QueueProperties(String provider) {
  boolean rabbitmqEnabled() {
    return "rabbitmq".equalsIgnoreCase(provider);
  }
}

@Configuration
class SecurityConfiguration {
  @Bean
  SecurityFilterChain securityFilterChain(HttpSecurity http, JwtAuthenticationFilter jwtAuthenticationFilter, ApiKeyAuthenticationFilter apiKeyAuthenticationFilter, SecurityProperties securityProperties) throws Exception {
    return http
        .csrf(AbstractHttpConfigurer::disable)
        .cors(cors -> {})
        .authorizeHttpRequests(auth -> {
          auth.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll();
          auth.requestMatchers("/api/health", "/actuator/health", "/api/auth/login").permitAll();
          if (securityProperties.authRequired()) {
            auth.requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").denyAll();
            auth.requestMatchers("/api/**").authenticated();
          } else {
            auth.requestMatchers("/api/**", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll();
          }
          auth.anyRequest().permitAll();
        })
        .addFilterBefore(apiKeyAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
        .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
        .build();
  }

  @Bean
  CorsConfigurationSource corsConfigurationSource(SecurityProperties securityProperties) {
    CorsConfiguration configuration = new CorsConfiguration();
    List<String> allowedOrigins = securityProperties.allowedOrigins() == null || securityProperties.allowedOrigins().isEmpty()
        ? List.of("http://127.0.0.1:5173", "http://127.0.0.1:5174", "http://127.0.0.1:5175", "http://localhost:5173", "http://localhost:5175")
        : securityProperties.allowedOrigins();
    if (allowedOrigins.contains("*")) {
      configuration.setAllowedOriginPatterns(List.of("*"));
      configuration.setAllowCredentials(false);
    } else {
      configuration.setAllowedOrigins(allowedOrigins);
      configuration.setAllowCredentials(true);
    }
    configuration.setAllowedMethods(List.of("GET", "POST", "PATCH", "DELETE", "OPTIONS"));
    configuration.setAllowedHeaders(List.of("*"));
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", configuration);
    return source;
  }

  @Bean
  PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
  }

  @Bean
  UserDetailsService userDetailsService(UserAccountRepository users) {
    return email -> users.findByEmail(email)
        .map(user -> new org.springframework.security.core.userdetails.User(
            user.email,
            user.passwordHash,
            List.of(new SimpleGrantedAuthority(user.role))
        ))
        .orElseThrow(() -> new UsernameNotFoundException("User not found"));
  }

  @Bean
  ObjectMapper objectMapper() {
    return new ObjectMapper();
  }

  @Bean
  Queue reviewAnalysisQueue() {
    return new Queue("review.analysis", true);
  }

  @Bean
  Queue reportGenerationQueue() {
    return new Queue("report.generation", true);
  }

  @Bean
  CommandLineRunner seedAdmin(SecurityProperties securityProperties, OrganizationRepository organizationRepository, UserAccountRepository userAccountRepository, PasswordEncoder passwordEncoder) {
    return args -> {
      if (userAccountRepository.findByEmail(securityProperties.defaultAdminEmail()).isPresent()) return;
      Organization organization = organizationRepository.save(new Organization("Modaly Demo Organization", PlanType.BUSINESS));
      UserAccount user = new UserAccount(organization, securityProperties.defaultAdminEmail(), passwordEncoder.encode(securityProperties.defaultAdminPassword()));
      userAccountRepository.save(user);
    };
  }

  @Bean
  CommandLineRunner repairSchema(JdbcTemplate jdbcTemplate) {
    return args -> {
      executeIgnoreFailure(jdbcTemplate, "ALTER TABLE extracted_fields ADD COLUMN IF NOT EXISTS normalized_value TEXT");
      executeIgnoreFailure(jdbcTemplate, "ALTER TABLE extracted_fields ADD COLUMN IF NOT EXISTS bbox_source VARCHAR(255) DEFAULT 'none' NOT NULL");
      executeIgnoreFailure(jdbcTemplate, "ALTER TABLE extracted_fields ADD COLUMN IF NOT EXISTS needs_human_review BOOLEAN DEFAULT TRUE NOT NULL");
      executeIgnoreFailure(jdbcTemplate, "ALTER TABLE validation_results ADD COLUMN IF NOT EXISTS score_impact INTEGER DEFAULT 0 NOT NULL");
      executeIgnoreFailure(jdbcTemplate, "ALTER TABLE document_files ADD COLUMN IF NOT EXISTS source_safe BOOLEAN DEFAULT FALSE NOT NULL");
      executeIgnoreFailure(jdbcTemplate, "ALTER TABLE document_files ADD COLUMN IF NOT EXISTS server_pii_detection_count INTEGER DEFAULT 0 NOT NULL");
      executeIgnoreFailure(jdbcTemplate, "ALTER TABLE review_cases ADD COLUMN IF NOT EXISTS assignee_name VARCHAR(255) DEFAULT '미배정'");
      executeIgnoreFailure(jdbcTemplate, "ALTER TABLE review_cases ADD COLUMN IF NOT EXISTS approver_name VARCHAR(255) DEFAULT ''");
      executeIgnoreFailure(jdbcTemplate, "ALTER TABLE review_cases ADD COLUMN IF NOT EXISTS api_request_id VARCHAR(128) DEFAULT ''");
      executeIgnoreFailure(jdbcTemplate, "ALTER TABLE review_cases ADD COLUMN IF NOT EXISTS approval_status VARCHAR(32) DEFAULT 'draft' NOT NULL");
      executeIgnoreFailure(jdbcTemplate, "ALTER TABLE review_cases ADD COLUMN IF NOT EXISTS approved_at TIMESTAMP WITH TIME ZONE");
    };
  }

  private void executeIgnoreFailure(JdbcTemplate jdbcTemplate, String sql) {
    try {
      jdbcTemplate.execute(sql);
    } catch (Exception ignored) {
    }
  }
}

@Component
class ApiKeyAuthenticationFilter extends OncePerRequestFilter {
  private final ApiClientRepository apiClients;

  ApiKeyAuthenticationFilter(ApiClientRepository apiClients) {
    this.apiClients = apiClients;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
    String apiKey = request.getHeader("X-API-Key");
    if (apiKey != null && !apiKey.isBlank()) {
      String prefix = ApiKeyService.prefix(apiKey);
      String hash = ApiKeyService.hash(apiKey);
      apiClients.findByKeyPrefix(prefix)
          .filter(client -> client.status == ApiClientStatus.active)
          .filter(client -> client.keyHash.equals(hash))
          .ifPresent(client -> {
            var auth = new UsernamePasswordAuthenticationToken(
                "api:" + client.keyPrefix,
                null,
                List.of(new SimpleGrantedAuthority("ROLE_API"))
            );
            auth.setDetails(client);
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
          });
    }
    filterChain.doFilter(request, response);
  }
}

@Component
class JwtService {
  private final SecurityProperties properties;
  private final ObjectMapper objectMapper;

  JwtService(SecurityProperties properties, ObjectMapper objectMapper) {
    this.properties = properties;
    this.objectMapper = objectMapper;
  }

  String issue(String email) {
    try {
      String header = base64Url(objectMapper.writeValueAsBytes(Map.of("alg", "HS256", "typ", "JWT")));
      String payload = base64Url(objectMapper.writeValueAsBytes(Map.of(
          "sub", email,
          "iat", Instant.now().getEpochSecond(),
          "exp", Instant.now().plusSeconds(60L * 60L * 12L).getEpochSecond()
      )));
      String signature = sign(header + "." + payload);
      return header + "." + payload + "." + signature;
    } catch (Exception error) {
      throw new IllegalStateException("JWT 발급에 실패했습니다.", error);
    }
  }

  Optional<String> subject(String token) {
    try {
      String[] parts = token.split("\\.");
      if (parts.length != 3) return Optional.empty();
      if (!sign(parts[0] + "." + parts[1]).equals(parts[2])) return Optional.empty();
      @SuppressWarnings("unchecked")
      Map<String, Object> payload = objectMapper.readValue(Base64.getUrlDecoder().decode(parts[1]), Map.class);
      Number exp = (Number) payload.get("exp");
      if (exp == null || exp.longValue() < Instant.now().getEpochSecond()) return Optional.empty();
      return Optional.ofNullable((String) payload.get("sub"));
    } catch (Exception ignored) {
      return Optional.empty();
    }
  }

  private String sign(String value) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(properties.jwtSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return base64Url(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
  }

  private String base64Url(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}

@Component
class JwtAuthenticationFilter extends OncePerRequestFilter {
  private final JwtService jwtService;
  private final UserAccountRepository users;

  JwtAuthenticationFilter(JwtService jwtService, UserAccountRepository users) {
    this.jwtService = jwtService;
    this.users = users;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
    String header = request.getHeader("Authorization");
    if (header != null && header.startsWith("Bearer ")) {
      jwtService.subject(header.substring(7))
          .flatMap(users::findByEmail)
          .ifPresent(user -> {
            var auth = new UsernamePasswordAuthenticationToken(user.email, null, List.of(new SimpleGrantedAuthority(user.role)));
            auth.setDetails(user);
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
          });
    }
    filterChain.doFilter(request, response);
  }
}

@RestControllerAdvice
class ApiExceptionHandler {
  private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

  @ExceptionHandler(IllegalArgumentException.class)
  org.springframework.http.ResponseEntity<ErrorResponse> handleBadRequest(IllegalArgumentException error) {
    return org.springframework.http.ResponseEntity.badRequest().body(new ErrorResponse(error.getMessage()));
  }

  @ExceptionHandler(SecurityException.class)
  org.springframework.http.ResponseEntity<ErrorResponse> handleSecurity(SecurityException error) {
    return org.springframework.http.ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ErrorResponse(error.getMessage()));
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  org.springframework.http.ResponseEntity<ErrorResponse> handleUnsupportedMethod(HttpRequestMethodNotSupportedException error) {
    return org.springframework.http.ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
        .contentType(MediaType.APPLICATION_JSON)
        .body(new ErrorResponse("지원하지 않는 요청 방식입니다."));
  }

  @ExceptionHandler(NoResourceFoundException.class)
  org.springframework.http.ResponseEntity<ErrorResponse> handleMissingResource(NoResourceFoundException error) {
    return org.springframework.http.ResponseEntity.status(HttpStatus.NOT_FOUND)
        .contentType(MediaType.APPLICATION_JSON)
        .body(new ErrorResponse("요청한 API 경로를 찾을 수 없습니다."));
  }

  @ExceptionHandler(Exception.class)
  org.springframework.http.ResponseEntity<ErrorResponse> handleServer(Exception error) {
    LOG.error("Unhandled API exception", error);
    return org.springframework.http.ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .contentType(MediaType.APPLICATION_JSON)
        .body(new ErrorResponse("서버 처리 중 오류가 발생했습니다."));
  }
}
