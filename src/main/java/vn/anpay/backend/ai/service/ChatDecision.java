package vn.anpay.backend.ai.service;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.regex.Pattern;

/** The provider can select a read-only operation, never an account ID, query or financial result. */
record ChatDecision(Intent intent, String period, View view, String answer) implements OpenAiClient.Turn {
    enum Intent {
        GENERAL, CLARIFY, REFUSE, COMPOSE,
        BALANCE, WALLET_CODE, WALLET_STATUS, HELD_BALANCE, WALLET_OVERVIEW, LINKED_BANKS,
        RECENT_TRANSACTIONS, LAST_TRANSACTION, PHONE_VERIFIED, FULL_NAME, EMAIL, PHONE, CONTACTS,
        BIRTH_DATE, GENDER, ADDRESS, ACCOUNT_STATUS, PROFILE,
        INCOME, SPENDING, CASH_FLOW, SERVICES, PROMOTIONS, MONTH_ONLY;

        boolean hasAnswer() {
            return this == GENERAL || this == CLARIFY || this == MONTH_ONLY;
        }

        boolean monthly() {
            return switch (this) {
                case INCOME, SPENDING, CASH_FLOW, SERVICES, PROMOTIONS, MONTH_ONLY -> true;
                default -> false;
            };
        }
    }
    private static final String MONTH_OPTIONS =
            "CURRENT|PREVIOUS|INVALID|MULTIPLE|((19[0-9]{2}|20[0-9]{2}|LAST_YEAR)-)?(0[1-9]|1[0-2])";
    static final Pattern MONTH = Pattern.compile("^(" + MONTH_OPTIONS + ")$");
    private static final List<Intent> MESSAGES = List.of(
            Intent.GENERAL, Intent.CLARIFY, Intent.REFUSE, Intent.MONTH_ONLY, Intent.COMPOSE);
    enum View { DEFAULT, TOTALS, DETAILS }

    static void configure(ObjectNode format) {
        format.put("type", "json_schema").put("name", "anpay_chat").put("strict", true);
        var schema = format.putObject("schema");
        schema.put("type", "object").put("additionalProperties", false);
        var fields = schema.putObject("properties");
        choices(fields, "intent", MESSAGES.toArray(Intent[]::new));
        fields.putObject("period").put("type", "string").put("pattern", "^(UNSPECIFIED|" + MONTH_OPTIONS + ")$");
        choices(fields, "view", View.values());
        fields.putObject("answer").put("type", "string");
        schema.putArray("required").add("intent").add("period").add("view").add("answer");
    }

    static void choices(ObjectNode fields, String name, Enum<?>[] values) {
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
        if (!MESSAGES.contains(intent)) throw new IllegalArgumentException();
        if (intent.monthly()) {
            if (!MONTH.matcher(period).matches()) throw new IllegalArgumentException();
        } else if (!period.equals("UNSPECIFIED") || view != View.DEFAULT) {
            throw new IllegalArgumentException();
        }
        if (intent.hasAnswer() || intent == Intent.COMPOSE) {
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
