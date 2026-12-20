package org.blackhuhu.commandsystem.backend.command;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;

/** 匹配前只确定词边界，匹配成功后再按终点模板解出具名参数。 */
final class CommandInput {
    private static final Set<String> TYPES = Set.of("", "string", "boolean", "long", "double", "list", "object");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");

    /** index 是参数在整条输入中的词序号，空类型沿用普通词和 JSON 自动识别规则。 */
    record Parameter(int index, String name, String type) {
        Parameter {
            if (!TYPES.contains(type)) throw new IllegalArgumentException("未知指令参数类型 " + type);
        }
    }

    // 输入分词时跳过空词，空串可唯一表示参数分支。
    static final String PARAMETER = "";
    private static final Pattern PLACEHOLDER = Pattern.compile("<([^<>:]+)(?::([^<>:]+))?>");

    record Template(List<String> path, List<CommandInput.Parameter> parameters) {
        String canonical() {
            var tokens = new ArrayList<>(path);
            for (var p : parameters)
                tokens.set(p.index(), "<" + p.name() + (p.type().isEmpty() ? "" : ":" + p.type()) + ">");
            return String.join(" ", tokens);
        }

        static Template parse(String template) {
            if (template.isBlank()) throw new IllegalArgumentException("指令模板不能为空");
            String[] words = template.strip().split("\\p{javaWhitespace}+");
            var parameters = new ArrayList<CommandInput.Parameter>();
            var names = new HashSet<String>();
            for (int i = 0; i < words.length; i++) {
                String word = words[i];
                if (word.startsWith("[") && word.endsWith("]")) {
                    word = "<" + word.substring(1, word.length() - 1) + ":list>";
                } else if (word.startsWith("{") && word.endsWith("}")) {
                    word = "<" + word.substring(1, word.length() - 1) + ":object>";
                }
                if (word.indexOf('[') >= 0 || word.indexOf(']') >= 0 || word.indexOf('{') >= 0 || word.indexOf('}') >= 0)
                    throw new IllegalArgumentException("无效容器占位符 " + word);
                if (!word.contains("<") && !word.contains(">")) continue;
                var match = PLACEHOLDER.matcher(word);
                if (!match.matches()) throw new IllegalArgumentException("无效占位符 " + word);
                String name = match.group(1);
                if (!names.add(name)) throw new IllegalArgumentException("重复参数 " + name);
                parameters.add(new CommandInput.Parameter(i, name, Objects.requireNonNullElse(match.group(2), "")));
                words[i] = PARAMETER;
            }
            return new Template(List.of(words), List.copyOf(parameters));
        }
    }

    private final DataCodecRegistry objects;
    private int remaining;

    CommandInput(DataCodecRegistry objects) {
        this.objects = objects;
    }

    List<String> split(String input) {
        if (input == null || input.isBlank()) throw new IllegalArgumentException("指令为空");
        if (input.length() > objects.limits().objectBytes() || input.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > objects.limits().objectBytes()) throw new IllegalArgumentException("指令过长");
        List<String> words = new ArrayList<>();
        int i = 0;
        while (i < input.length()) {
            if (Character.isWhitespace(input.charAt(i))) {
                i++;
                continue;
            }
            int start = i;
            if (isJson(input.charAt(i))) {
                i = jsonEnd(input, start);
                if (i < input.length() && !Character.isWhitespace(input.charAt(i))) {
                    throw new IllegalArgumentException("JSON 参数后需要空格");
                }
            } else {
                while (i < input.length() && !Character.isWhitespace(input.charAt(i))) i++;
            }
            words.add(input.substring(start, i));
            if (words.size() > objects.limits().elements()) throw new IllegalArgumentException("指令词数超限");
        }
        return words;
    }

    private static boolean isJson(char first) {
        return first == '[' || first == '{' || first == '"';
    }

    private static int jsonEnd(String input, int start) {
        int depth = 0;
        boolean quoted = false;
        for (int i = start; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (quoted && ch == '\\') {
                i++;
                continue;
            }
            if (ch == '"') quoted = !quoted;
            if (quoted) continue;
            if (ch == '[' || ch == '{') depth++;
            if (ch == ']' || ch == '}') depth--;
            if (depth == 0) return i + 1;
        }
        throw new IllegalArgumentException("指令参数未闭合");
    }

    DataObject bind(List<Parameter> parameters, List<String> words) {
        remaining = objects.limits().elements();
        var fields = new LinkedHashMap<String, Object>();
        for (Parameter parameter : parameters) {
            try {
                fields.put(parameter.name(), convert(parameter.type(), words.get(parameter.index())));
            } catch (IllegalArgumentException failure) {
                throw new IllegalArgumentException("指令参数无效 " + parameter.name(), failure);
            }
        }
        return fromMap(objects, fields);
    }

    private Object convert(String type, String word) {
        char first = word.charAt(0);
        return switch (type) {
            case "" -> isJson(first) ? parseJson(word) : word;
            case "string" -> {
                if (first == '[' || first == '{') throw new IllegalArgumentException("需要字符串");
                yield first == '"' ? parseJson(word) : word;
            }
            case "boolean" -> switch (word) {
                case "true" -> true;
                case "false" -> false;
                default -> throw new IllegalArgumentException("需要 true 或 false");
            };
            case "long" -> Long.parseLong(word);
            case "double" -> {
                if (!DECIMAL.matcher(word).matches()) throw new IllegalArgumentException("需要十进制数");
                double number = Double.parseDouble(word);
                if (!Double.isFinite(number)) throw new IllegalArgumentException("浮点数超限");
                yield number;
            }
            case "list" -> {
                if (first != '[') throw new IllegalArgumentException("需要 JSON 数组");
                yield parseJson(word);
            }
            case "object" -> {
                if (first != '{') throw new IllegalArgumentException("需要 JSON 对象");
                yield parseJson(word);
            }
            default -> throw new IllegalArgumentException("未知指令参数类型 " + type);
        };
    }

    private Object parseJson(String word) {
        try (var reader = new JsonReader(new StringReader(word))) {
            Object value = read(reader, 1);
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IllegalArgumentException("JSON 参数包含多余内容");
            return value;
        } catch (IOException | IllegalStateException e) {
            throw new IllegalArgumentException("无效的 JSON 指令参数", e);
        }
    }

    private Object read(JsonReader reader, int depth) throws IOException {
        if (--remaining < 0) throw new IllegalArgumentException("指令参数元素总数超限");
        JsonToken token = reader.peek();
        if ((token == JsonToken.BEGIN_ARRAY || token == JsonToken.BEGIN_OBJECT)
                && depth > objects.limits().depth()) throw new IllegalArgumentException("指令参数嵌套过深");
        return switch (token) {
            case BEGIN_ARRAY -> {
                var list = new ArrayList<>();
                reader.beginArray();
                while (reader.hasNext()) list.add(read(reader, depth + 1));
                reader.endArray();
                yield list;
            }
            case BEGIN_OBJECT -> {
                var map = new LinkedHashMap<String, Object>();
                reader.beginObject();
                while (reader.hasNext()) {
                    String key = reader.nextName();
                    if (key.isEmpty() || map.containsKey(key)) throw new IllegalArgumentException("JSON 字段为空或重复 " + key);
                    map.put(key, read(reader, depth + 1));
                }
                reader.endObject();
                yield map;
            }
            case STRING -> reader.nextString();
            case BOOLEAN -> reader.nextBoolean();
            case NUMBER -> {
                String number = reader.nextString();
                if (number.indexOf('.') < 0 && number.indexOf('E') < 0 && number.indexOf('e') < 0) {
                    yield Long.parseLong(number);
                }
                double value = Double.parseDouble(number);
                if (!Double.isFinite(value)) throw new IllegalArgumentException("JSON 数字超限");
                yield value;
            }
            case NULL -> {
                reader.nextNull();
                yield null;
            }
            default -> throw new IllegalArgumentException("无效的 JSON 参数 " + token);
        };
    }
}
