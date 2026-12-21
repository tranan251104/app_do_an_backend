package vn.anpay.backend.ai.service;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;

/** The provider can select a read-only operation, never an account ID, query or financial result. */
record ChatDecision(Intent intent, String period, View view, String answer) implements OpenAiClient.Turn {
    enum Intent {
        GENERAL, CLARIFY, REFUSE,
        BALANCE, WALLET_CODE, WALLET_STATUS, HELD_BALANCE, WALLET_OVERVIEW, LINKED_BANKS,
        RECENT_TRANSACTIONS, LAST_TRANSACTION, PHONE_VERIFIED, FULL_NAME, EMAIL, PHONE, CONTACTS,
        BIRTH_DATE, GENDER, ADDRESS, ACCOUNT_STATUS, PROFILE,
        INCOME, SPENDING, CASH_FLOW, SERVICES, PROMOTIONS;

        boolean hasAnswer() {
            return this == GENERAL || this == CLARIFY;
        }

        boolean monthly() {
            return switch (this) {
                case INCOME, SPENDING, CASH_FLOW, SERVICES, PROMOTIONS -> true;
                default -> false;
            };
        }
    }
    static boolean validMonth(String value) {
        if (List.of("CURRENT", "PREVIOUS", "INVALID", "MULTIPLE").contains(value)) return true;
        String month = value;
        if (value.startsWith("LAST_YEAR-")) month = value.substring(10);
        else if (value.length() == 7 && value.charAt(4) == '-') {
            String year = value.substring(0, 4);
            if (!digits(year) || Integer.parseInt(year) < 1900 || Integer.parseInt(year) > 2099) return false;
            month = value.substring(5);
        }
        return month.length() == 2 && digits(month) && Integer.parseInt(month) >= 1 && Integer.parseInt(month) <= 12;
    }

    private static boolean digits(String value) {
        return value.chars().allMatch(c -> c >= '0' && c <= '9');
    }
    // LOOKUP is represented by native function calls only, never by an assistant message.
    private static final List<Intent> MESSAGES = List.of(Intent.GENERAL, Intent.CLARIFY, Intent.REFUSE);
    enum View { DEFAULT, TOTALS, DETAILS }

    static void configure(ObjectNode format) {
        format.put("type", "json_schema").put("name", "anpay_chat").put("strict", true);
        var schema = format.putObject("schema");
        schema.put("type", "object").put("additionalProperties", false);
        var fields = schema.putObject("properties");
        choices(fields, "intent", MESSAGES.toArray(Intent[]::new));
        fields.putObject("period").put("type", "string").put("description",
                "UNSPECIFIED, hoặc kỳ báo cáo khi hỏi lại về chủ đề.");
        choices(fields, "view", View.DEFAULT);
        fields.putObject("answer").put("type", "string");
        schema.putArray("required").add("intent").add("period").add("view").add("answer");
    }

    static void choices(ObjectNode fields, String name, Enum<?>... values) {
        var options = fields.putObject(name).put("type", "string").putArray("enum");
        for (var value : values) options.add(value.name());
    }

    static JsonNode readObject(ObjectMapper mapper, String json) {
        JsonNode node = mapper.readerFor(JsonNode.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .readValue(json);
        if (node == null || !node.isObject()) throw new IllegalArgumentException();
        return node;
    }

    static ChatDecision parse(ObjectMapper mapper, String json) {
        var node = readObject(mapper, json);
        if (node.size() != 4) throw new IllegalArgumentException();
        var intent = Intent.valueOf(field(node, "intent"));
        String period = field(node, "period");
        var view = View.valueOf(field(node, "view"));
        String answer = field(node, "answer");
        if (!MESSAGES.contains(intent) || view != View.DEFAULT) throw new IllegalArgumentException();
        if (!period.equals("UNSPECIFIED") && (intent != Intent.CLARIFY || !validMonth(period))) {
            throw new IllegalArgumentException();
        }
        if (intent.hasAnswer()) {
            if (answer.isBlank()) throw new IllegalArgumentException();
        } else if (!answer.isEmpty()) {
            throw new IllegalArgumentException();
        }
        return new ChatDecision(intent, period, view, answer);
    }

    static String field(JsonNode node, String name) {
        var value = node.path(name);
        if (!value.isString()) throw new IllegalArgumentException();
        return value.asString();
    }
}
