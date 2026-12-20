package vn.anpay.backend.ai.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.ObjectMapper;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.common.security.CurrentUser;

import java.io.IOException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OpenAiClientTest {
    private OpenAiClient client;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        client = new OpenAiClient(new ObjectMapper(), "test-key", "gpt-6-luna");
        server = MockRestServiceServer.bindTo(
                (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate")).build();
    }

    @Test
    void sendsOnlyScreenedQuestionWithoutIdentityAndReadsAllTextParts() {
        server.expect(requestTo("https://api.openai.com/v1/responses"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-key"))
                .andExpect(content().json("""
                        {"model":"gpt-6-luna","reasoning":{"effort":"none"},
                         "instructions":"Bạn là trợ lý AnPay. Trả lời trực tiếp câu hỏi bằng tiếng Việt, ngắn gọn, dùng văn bản thuần. Bạn không có quyền truy cập dữ liệu AnPay hay thực hiện giao dịch. Không bịa thông tin tài khoản, số dư, giao dịch hoặc kết quả thao tác. Không yêu cầu hay tiết lộ email, số điện thoại, mật khẩu, mã xác thực, token hoặc thông tin tài khoản người khác.",
                         "input":"thu nhập 12 triệu thì lập ngân sách ra sao?",
                         "store":false,"max_output_tokens":1024}
                        """, JsonCompareMode.STRICT))
                .andRespond(withSuccess("""
                        {"status":"completed","output":[
                          {"type":"reasoning","summary":[]},
                          {"type":"message","content":[
                            {"type":"output_text","text":"Chia ngân sách theo mục."},
                            {"type":"output_text","text":"Theo dõi đều đặn."}]}]}
                        """, MediaType.APPLICATION_JSON));
        var service = new FinancialAiService(mock(AccountChatService.class), mock(MonthlyActivityChat.class), client);
        assertThat(service.chat(new CurrentUser(UUID.randomUUID(), UUID.randomUUID()), "Mình tên An, thu nhập 12 triệu thì lập ngân sách ra sao?"))
                .isEqualTo("Chia ngân sách theo mục.\nTheo dõi đều đặn.");
        server.verify();
    }

    @Test
    void missingKeyDoesNotMakeHttpRequest() {
        var unconfigured = new OpenAiClient(new ObjectMapper(), " ", "gpt-6-luna");
        assertThatThrownBy(() -> unconfigured.generateContent("Lập ngân sách?"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.code()).isEqualTo("AI_NOT_CONFIGURED");
                    assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 429, 500})
    void upstreamErrorsAreNotSuccessfulReplies(int status) {
        server.expect(anything()).andRespond(withStatus(HttpStatus.valueOf(status))
                .body("sensitive upstream error"));
        assertThatThrownBy(() -> client.generateContent("Lập ngân sách?"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.code()).isEqualTo(status == 429 ? "AI_RATE_LIMITED" : "AI_UPSTREAM_ERROR");
                    assertThat(e.getMessage()).doesNotContain("sensitive");
                });
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-json", "{}", "{\"status\":\"completed\",\"output\":[]}",
            "{\"status\":\"incomplete\",\"output\":[]}",
            "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"refusal\",\"refusal\":\"No\"}]}]}"})
    void invalidIncompleteOrRefusedResponseIsAnError(String response) {
        server.expect(anything()).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.generateContent("Lập ngân sách?"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.code()).isEqualTo("AI_INVALID_RESPONSE"));
        server.verify();
    }

    @Test
    void connectionFailureIsAnError() {
        server.expect(anything()).andRespond(withException(new IOException("connection timed out")));
        assertThatThrownBy(() -> client.generateContent("Lập ngân sách?"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.code()).isEqualTo("AI_CONNECTION_ERROR"));
        server.verify();
    }
}
