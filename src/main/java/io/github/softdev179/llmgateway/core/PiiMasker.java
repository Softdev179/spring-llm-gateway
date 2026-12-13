package io.github.softdev179.llmgateway.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks Indian banking identifiers in prompts before they leave the bank's network.
 * Same rules and order as ReguLens' pii.py: most specific first, so a 16-digit card number
 * is labelled CARD rather than ACCOUNT. Cards are Luhn-checked to avoid masking any long number.
 */
public final class PiiMasker {

    private record Rule(String label, Pattern pattern, Predicate<String> digitsValidator) {
    }

    private static final List<Rule> RULES = List.of(
            new Rule("EMAIL", Pattern.compile("\\b[\\w.+-]+@[\\w-]+\\.[\\w.-]+\\b"), null),
            new Rule("PAN", Pattern.compile("\\b[A-Z]{5}[0-9]{4}[A-Z]\\b"), null),
            new Rule("IFSC", Pattern.compile("\\b[A-Z]{4}0[A-Z0-9]{6}\\b"), null),
            new Rule("CARD", Pattern.compile("\\b(?:\\d[ -]?){13,19}\\b"),
                    d -> d.length() >= 13 && d.length() <= 19 && luhn(d)),
            new Rule("AADHAAR", Pattern.compile("\\b[2-9]\\d{3}[ -]?\\d{4}[ -]?\\d{4}\\b"), null),
            new Rule("PHONE", Pattern.compile("(?<!\\d)(?:\\+91[ -]?|0)?[6-9]\\d{9}(?!\\d)"), null),
            new Rule("ACCOUNT", Pattern.compile("\\b\\d{9,18}\\b"), null));

    public record Result(String text, Map<String, Integer> counts) {
    }

    public static Result mask(String text) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        String out = text;
        for (Rule rule : RULES) {
            Matcher m = rule.pattern().matcher(out);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String match = m.group();
                String replacement = match;
                if (rule.digitsValidator() == null || rule.digitsValidator().test(match.replaceAll("\\D", ""))) {
                    replacement = "<" + rule.label() + ">";
                    counts.merge(rule.label(), 1, Integer::sum);
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
            m.appendTail(sb);
            out = sb.toString();
        }
        return new Result(out, counts);
    }

    static boolean luhn(String digits) {
        int sum = 0;
        int parity = digits.length() % 2;
        for (int i = 0; i < digits.length(); i++) {
            int d = digits.charAt(i) - '0';
            if (i % 2 == parity) {
                d *= 2;
                if (d > 9) d -= 9;
            }
            sum += d;
        }
        return sum % 10 == 0;
    }

    private PiiMasker() {
    }
}
