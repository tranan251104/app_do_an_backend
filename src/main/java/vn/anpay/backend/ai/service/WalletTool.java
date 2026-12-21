package vn.anpay.backend.ai.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

import java.util.List;

import static vn.anpay.backend.ai.service.ChatDecision.Intent.*;

/** The same allowlist defines the provider schema and validates every call on the server. */
enum WalletTool {
    getWalletBalance("Số dư khả dụng, tiền tạm giữ, mã/số tài khoản AnPay, trạng thái hoặc tổng quan ví.",
            BALANCE, HELD_BALANCE, WALLET_CODE, WALLET_STATUS, WALLET_OVERVIEW),
    getTransactions("Một giao dịch mới nhất hoặc tối đa năm giao dịch gần đây.",
            LAST_TRANSACTION, RECENT_TRANSACTIONS),
    getCashFlow("INCOME là tiền vào, SPENDING là tiền ra, CASH_FLOW gồm cả hai trong tháng. DETAILS gồm nhóm giao dịch theo số tiền và tỷ trọng.",
            INCOME, SPENDING, CASH_FLOW),
    getFinancialAdvice("Chỉ khi cần tư vấn dựa trên số liệu cá nhân. BALANCE lấy số dư khả dụng với period UNSPECIFIED. "
            + "INCOME, SPENDING hoặc CASH_FLOW lấy tổng theo tháng. Mỗi lệnh chỉ lấy một mục.",
            BALANCE, INCOME, SPENDING, CASH_FLOW),
    getUsedServices("Tiện ích có giao dịch thành công trong tháng.", SERVICES),
    getUsedPromotions("Ưu đãi đã dùng trong tháng.", PROMOTIONS),
    getMyProfile("Chỉ chọn trường người dùng yêu cầu. PROFILE chỉ khi hỏi toàn bộ hồ sơ.",
            FULL_NAME, EMAIL, PHONE, CONTACTS, PHONE_VERIFIED, BIRTH_DATE, GENDER, ADDRESS, ACCOUNT_STATUS, PROFILE),
    getLinkedBanks("Ngân hàng liên kết với số tài khoản đã che.", LINKED_BANKS);

    private final String description;
    private final List<ChatDecision.Intent> operations;

    WalletTool(String description, ChatDecision.Intent... operations) {
        this.description = description;
        this.operations = List.of(operations);
    }

    private boolean needsPeriod() {
        return operations.stream().anyMatch(ChatDecision.Intent::monthly);
    }

    private boolean needsView() {
        return this != getFinancialAdvice && needsPeriod();
    }

    static void configure(ArrayNode tools) {
        for (var tool : values()) {
            var spec = tools.addObject();
            spec.put("type", "function").put("name", tool.name()).put("description", tool.description).put("strict", true);
            var params = spec.putObject("parameters");
            params.put("type", "object").put("additionalProperties", false);
            var fields = params.putObject("properties");
            var required = params.putArray("required");
            if (tool.operations.size() > 1) {
                ChatDecision.choices(fields, "field", tool.operations.toArray(ChatDecision.Intent[]::new));
                required.add("field");
            }
            if (tool.needsPeriod()) {
                fields.putObject("period").put("type", "string").put("description",
                        "CURRENT, PREVIOUS, MM, YYYY-MM, LAST_YEAR-MM, INVALID, MULTIPLE. BALANCE dùng UNSPECIFIED.");
                required.add("period");
            }
            if (tool.needsView()) {
                ChatDecision.choices(fields, "view", ChatDecision.View.values());
                required.add("view");
            }
        }
    }

    record Call(String id, ChatDecision request, boolean advice) {
        Call(String id, ChatDecision request) {
            this(id, request, false);
        }
    }

    static Call parse(ObjectMapper mapper, JsonNode item) {
        String id = ChatDecision.field(item, "call_id");
        if (id.isEmpty() || id.length() > 128 || !id.chars().allMatch(c ->
                c == '-' || c == '_' || c < 128 && Character.isLetterOrDigit(c))) throw new IllegalArgumentException();
        var tool = valueOf(ChatDecision.field(item, "name"));
        var args = ChatDecision.readObject(mapper, ChatDecision.field(item, "arguments"));
        boolean advice = tool == getFinancialAdvice;
        int expected = (tool.operations.size() > 1 ? 1 : 0) + (tool.needsPeriod() ? 1 : 0) + (tool.needsView() ? 1 : 0);
        if (args.size() != expected) throw new IllegalArgumentException();
        var intent = tool.operations.size() == 1 ? tool.operations.getFirst()
                : ChatDecision.Intent.valueOf(ChatDecision.field(args, "field"));
        if (!tool.operations.contains(intent)) throw new IllegalArgumentException();
        String period = "UNSPECIFIED";
        var view = ChatDecision.View.DEFAULT;
        if (tool.needsPeriod()) {
            period = ChatDecision.field(args, "period");
            if (intent.monthly() ? !ChatDecision.validMonth(period) : !"UNSPECIFIED".equals(period)) {
                throw new IllegalArgumentException();
            }
            if (tool.needsView()) view = ChatDecision.View.valueOf(ChatDecision.field(args, "view"));
            else if (intent.monthly()) view = ChatDecision.View.TOTALS;
        }
        return new Call(id, new ChatDecision(intent, period, view, ""), advice);
    }
}
