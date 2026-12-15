package io.github.liqihua.groundedrun.retrieval;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Use identical identifier boundaries in query planning, indexing and result filtering. */
public final class BusinessCodes {
    private static final Pattern CODE = Pattern.compile("[a-z0-9]+(?:[-_.][a-z0-9]+)+");

    private static final Pattern NUMBER = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");

    // A model number like AX-410D is not a measurement of 410.
    public static Set<String> numbers(String text) {
        var plain = CODE.matcher(text.toLowerCase(Locale.ROOT)).replaceAll(m ->
                m.group().chars().anyMatch(Character::isLetter) ? " " : m.group());
        var result = new HashSet<String>();
        NUMBER.matcher(plain).results().forEach(m -> result.add(m.group()));
        return result;
    }

    private BusinessCodes() {}

    public static Set<String> codes(String text) {
        var result = new HashSet<String>();
        var matcher = CODE.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String code = matcher.group();
            if (code.chars().anyMatch(Character::isDigit)
                    && code.chars().anyMatch(Character::isLetter)) {
                result.add(code);
            }
        }
        return result;
    }
}
