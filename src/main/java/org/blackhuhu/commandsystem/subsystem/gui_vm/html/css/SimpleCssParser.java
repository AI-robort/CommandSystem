package org.blackhuhu.commandsystem.subsystem.gui_vm.html.css;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssCombinator;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssExecutor;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssParser;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRule;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 最小 CSS 解析器：注释、规则块、逗号分组、四种组合器、tag / #id / .class / 伪类。
 *
 * <p>跳过 {@code @media} 等 @规则块；不支持属性选择器、转义、嵌套和声明值里的分号。
 * 伪类从选择器片段中剥离并汇总到规则条件，剩余片段由页面匹配。
 *
 * <p>无状态、可复用；语法错误抛 {@link IllegalArgumentException}。
 */
public final class SimpleCssParser implements CssParser {
    private static final Pattern CSS_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern CSS_TOKEN = Pattern.compile("[^\\s>+~]+|[>+~]");
    private static final Pattern CSS_PSEUDO = Pattern.compile(":([\\p{L}_-][\\p{L}\\p{N}_-]*)");
    private static final Pattern CSS_ID = Pattern.compile("#[\\p{L}_-][\\p{L}\\p{N}_-]*");
    private static final Pattern CSS_CLASS = Pattern.compile("\\.[\\p{L}_-][\\p{L}\\p{N}_-]*");
    private static final Pattern CSS_TAG = Pattern.compile("^[\\p{L}_-][\\p{L}\\p{N}_-]*");
    private static final Pattern FRAGMENT = Pattern.compile(
            "(?:\\*|[\\p{L}_-][\\p{L}\\p{N}_-]*+)?(?:[.#][\\p{L}_-][\\p{L}\\p{N}_-]*+)*+");

    @Override
    public List<CssRule> parse(String source) {
        if (source == null) {
            throw new NullPointerException("source");
        }
        String text = CSS_COMMENT.matcher(source).replaceAll("");
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        List<CssRule> rules = new ArrayList<>();
        int index = 0;
        while (index < text.length()) {
            index = skipWhitespace(text, index);
            if (index >= text.length()) {
                break;
            }
            if (text.charAt(index) == '@') {
                index = skipAtRule(text, index);
                continue;
            }
            int brace = text.indexOf('{', index);
            if (brace < 0) {
                throw new IllegalArgumentException("CSS 规则缺少 '{': " + text.substring(index));
            }
            int end = matchingBrace(text, brace);
            String selectorText = text.substring(index, brace).trim();
            String body = text.substring(brace + 1, end);
            CssExecutor executor = new SimpleCssExecutor(parseDeclarations(body));
            for (String group : selectorText.split(",", -1)) {
                rules.add(parseSelector(group.trim(), executor));
            }
            index = end + 1;
        }
        return List.copyOf(rules);
    }

    private static int skipWhitespace(String text, int index) {
        while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
            index++;
        }
        return index;
    }

    /** 跳过一条 @ 规则：以分号结束的声明式规则，或成块的 @media 等。 */
    private static int skipAtRule(String text, int index) {
        int brace = text.indexOf('{', index);
        int semicolon = text.indexOf(';', index);
        if (semicolon >= 0 && (brace < 0 || semicolon < brace)) {
            return semicolon + 1;
        }
        if (brace < 0) {
            return text.length();
        }
        return matchingBrace(text, brace) + 1;
    }

    /** 从 '{' 开始找到配对的 '}'，返回其下标；不配对时抛异常。 */
    private static int matchingBrace(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        throw new IllegalArgumentException("CSS 规则块未闭合");
    }

    private static CssRule parseSelector(String text, CssExecutor executor) {
        List<String> fragments = new ArrayList<>();
        List<CssCombinator> combinators = new ArrayList<>();
        Set<String> pseudoClasses = new LinkedHashSet<>();
        int pseudoCount = 0;
        Matcher matcher = CSS_TOKEN.matcher(text);
        CssCombinator explicit = null;
        while (matcher.find()) {
            String token = matcher.group();
            if (token.length() == 1) {
                CssCombinator combinator = switch (token.charAt(0)) {
                    case '>' -> CssCombinator.CHILD;
                    case '+' -> CssCombinator.ADJACENT_SIBLING;
                    case '~' -> CssCombinator.GENERAL_SIBLING;
                    default -> null;
                };
                if (combinator != null) {
                    if (fragments.isEmpty() || explicit != null) {
                        throw new IllegalArgumentException("CSS 连接关系缺少选择器: " + text);
                    }
                    explicit = combinator;
                    continue;
                }
            }
            if (!fragments.isEmpty()) {
                combinators.add(explicit == null ? CssCombinator.DESCENDANT : explicit);
            }
            explicit = null;
            pseudoCount += count(CSS_PSEUDO, token);
            String fragment = stripPseudo(token, pseudoClasses);
            if (!FRAGMENT.matcher(fragment).matches()) {
                throw new IllegalArgumentException("CSS 选择器格式错误: " + token);
            }
            fragments.add(fragment);
        }
        if (fragments.isEmpty() || explicit != null) {
            throw new IllegalArgumentException("CSS 选择器不完整: " + text);
        }
        return new SimpleCssRule(fragments, combinators,
                specificity(fragments, pseudoCount), pseudoClasses, executor);
    }

    /** 剥离片段中的伪类，返回可交给身份匹配的剩余片段；只剩伪类时按通配处理。 */
    private static String stripPseudo(String token, Set<String> pseudoClasses) {
        Matcher matcher = CSS_PSEUDO.matcher(token);
        StringBuilder builder = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            pseudoClasses.add(matcher.group(1));
            builder.append(token, last, matcher.start());
            last = matcher.end();
        }
        builder.append(token, last, token.length());
        String result = builder.toString();
        return result.isEmpty() ? "*" : result;
    }

    private static CssRule.Specificity specificity(List<String> fragments, int pseudoCount) {
        int ids = 0;
        int classes = pseudoCount;
        int tags = 0;
        for (String fragment : fragments) {
            ids += count(CSS_ID, fragment);
            classes += count(CSS_CLASS, fragment);
            tags += CSS_TAG.matcher(fragment).find() ? 1 : 0;
        }
        return new CssRule.Specificity(ids, classes, tags);
    }

    private static int count(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    public static Map<String, String> parseDeclarations(String body) {
        Map<String, String> declarations = new LinkedHashMap<>();
        for (String part : body.split(";")) {
            String declaration = part.trim();
            if (declaration.isEmpty()) {
                continue;
            }
            int colon = declaration.indexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("CSS 声明缺少属性名: " + declaration);
            }
            String key = declaration.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = declaration.substring(colon + 1).trim();
            if (key.isEmpty() || value.isEmpty()) {
                continue;
            }
            if (key.indexOf('{') >= 0 || value.indexOf('{') >= 0) {
                throw new IllegalArgumentException("不支持嵌套 CSS 声明: " + declaration);
            }
            declarations.put(key, value);
        }
        return declarations;
    }
}
