package com.modaly.creditreview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "modaly.security.auth-required=true")
@ActiveProfiles("test")
class SecurityConfigurationTest {
  @Autowired
  WebApplicationContext context;

  @Autowired
  ObjectMapper objectMapper;

  MockMvc mvc;

  @BeforeEach
  void setUp() {
    mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
  }

  @Test
  void authRequiredModeBlocksApiUntilJwtLoginSucceeds() throws Exception {
    mvc.perform(get("/api/reviews"))
        .andExpect(status().is4xxClientError());

    MvcResult login = mvc.perform(post("/api/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(Map.of(
                "email", "admin@test.local",
                "password", "admin-test-password"
            ))))
        .andExpect(status().isOk())
        .andReturn();

    @SuppressWarnings("unchecked")
    Map<String, Object> loginBody = objectMapper.readValue(login.getResponse().getContentAsByteArray(), Map.class);
    String token = (String) loginBody.get("token");
    assertThat(token).isNotBlank();

    mvc.perform(get("/api/reviews").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isOk());
  }
}
