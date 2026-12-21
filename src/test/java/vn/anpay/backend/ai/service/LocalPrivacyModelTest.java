package vn.anpay.backend.ai.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;

class LocalPrivacyModelTest {
    private static final WalletChatPolicy POLICY = WalletChatPolicy.bundled();

    @Test
    void missingResourceNeverPermitsUnreviewedText() {
        assertThatThrownBy(() -> LocalPrivacyModel.load(null)).isInstanceOf(IOException.class);
        var missing = new WalletChatPolicy(null);
        assertThat(missing.available()).isFalse();
        assertThat(missing.screen("Xin chào", Optional::empty)).isEmpty();
        assertThat(missing.safeDraft(new ChatText("Xin chào"))).isFalse();
    }

    @Test
    void missingOrIncompatibleSpecialistModelIsNotAccepted() {
        assertThatThrownBy(() -> SensitiveValueModel.load(null)).isInstanceOf(IOException.class);
        for (String sample : new String[]{"bad", SensitiveValueModel.VERSION + "\n1\n",
                SensitiveValueModel.VERSION + "\n1\nbias" + "\t0".repeat(SensitiveValueModel.WIDTH)}) {
            var stream = new ByteArrayInputStream(sample.getBytes(StandardCharsets.UTF_8));
            assertThatThrownBy(() -> SensitiveValueModel.load(stream)).isInstanceOf(IOException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"bad", "anpay-privacy-v1\n0\n", "anpay-privacy-v1\n1\n",
            "anpay-privacy-v1\n1\nkey\t10", "anpay-privacy-v1\n1\nkey\t0\t0\t0\t0\t0\tbad"})
    void rejectsInvalidOrTruncatedModel(String data) {
        var input = new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> LocalPrivacyModel.load(input)).isInstanceOf(IOException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Xem số dư của trịnh quang huy",
            "tài khoản của luu phuong mai còn mấy đồng",
            "Số dư ví trần thị ánh tuyết bao nhiêu", "Tôi muốn xem số dư của phạm tuấn kiệt"})
    void masksAnEntireUnverifiedNameAndDisablesTools(String text) {
        var safe = POLICY.screen(text, () -> Optional.of("An Trần")).orElseThrow();
        assertThat(WalletChatPolicy.hasMaskedIdentifier(safe)).isTrue();
        assertThat(safe).doesNotContain("luu", "phuong", "mai", "trịnh", "quang", "huy", "trần", "thị", "ánh", "tuyết", "phạm", "tuấn", "kiệt");
    }

    @Test
    void localNameCheckAppliesToDraftsAndNeverUsesAPreviousProfile() {
        assertThat(POLICY.available()).isTrue();
        String question = "Ví An Trần còn bao nhiêu?";
        assertThat(POLICY.screen(question, () -> Optional.of("An Trần"))).contains("Ví của tôi còn bao nhiêu?");
        assertThat(POLICY.safeDraft(new ChatText(question))).isFalse();
        assertThat(POLICY.screen(question, () -> Optional.of("Duy Anh"))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Mình đang định chia lương để chi tiêu hợp lý, bạn gợi ý giúp nhé",
            "Tiền trong ví mình có đủ mua đồ Tết chưa?",
            "Mở Smart OTP tốn phí hằng năm không?",
            "Đổi PIN ở chỗ nào vậy bạn ơi?",
            "Tôi cần rút 100000 đồng từ số dư hiện tại có hợp lý không?",
            "Có thể nhận tiền từ bạn bè bằng QR không?",
            "Tổng kết các khoản thu chi hai tháng gần đây",
            "t12 ra sao",
            "Thế so với tháng trước thì khoản nào tăng mạnh?",
            "Tôi cần dùng ví để thanh toán tiền điện",
            "Giao dịch bị từ chối nhưng ví vẫn trừ tiền",
            "Tháng này tiền mình đi đâu hết vậy?",
            "So với tháng 10 có hao hơn không",
            "Đổi số điện thoại có phải xác minh lại ko",
            "Mất điện thoại thì khóa ví sao?",
            "Tôi muốn mở tài khoản cho con thì làm như thế nào?",
            "Số dư khả dụng khác gì số dư thực tế?",
            "Cách lấy lại mật khẩu khi quên?",
            "OTP và PIN khác nhau chỗ nào",
            "Tại sao tôi không nhận được mã OTP?",
            "Tôi mới thay điện thoại, cách đăng nhập lại?",
            "Mở ví có bị trừ phí dịch vụ ko",
            "Tôi đang có 200.000đ, bạn tính thử giúp tôi",
            "Mình được hoàn tiền qua đâu?",
            "Đổi mật khẩu có ảnh hưởng tới giao dịch không",
            "Giao dịch hôm nay tôi đã dùng hết bao nhiêu tiền?",
            "Cái khoản hôm trước tôi chi hết mấy đồng",
            "Thu nhập vừa rồi sao thấp thế",
            "Ở phần cá nhân có gì?",
            "Tôi tên gì và tài khoản tôi còn bao nhiêu tiền?"})
    void preservesNaturalSupportQuestions(String question) {
        assertThat(POLICY.screen(question, Optional::empty)).contains(question);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Mật khẩu của mình là xyz1234",
            "Mật khẩu là hoahongtim",
            "PIN của tôi là 7755",
            "Mình vừa được gửi OTP 111222",
            "Email là demo@example.com",
            "mật khẩu của mình là toiyeuvietnam",
            "số dư tài khoản Đinh Thiên Ân",
            "Kiểm tra giúp mình tài khoản Đồng Minh Hoàng",
            "Số dư của Phương Linh thế nào"})
    void protectsCredentialsAndUnverifiedIdentities(String question) {
        assertThat(POLICY.screen(question, () -> Optional.of("An Trần"))).isEmpty();
    }
}
