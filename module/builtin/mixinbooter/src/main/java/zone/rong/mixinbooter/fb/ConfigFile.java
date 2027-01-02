package zone.rong.mixinbooter.fb;

import net.minecraft.launchwrapper.Launch;
import org.spongepowered.asm.logging.ILogger;
import org.spongepowered.asm.service.MixinService;
import zone.rong.mixinbooter.Tags;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ConfigFile {

    private static final String NAME = "(?:\"([^\"]*)\"|([^\\s\"=<{}]+))";
    private static final Pattern VALUE = Pattern.compile("(L?[A-Z]):" + NAME + "=(.*)");
    private static final Pattern LIST = Pattern.compile("(L?[A-Z]):" + NAME + "\\s*<");
    private static final Pattern CATEGORY = Pattern.compile(NAME + "\\s*\\{");

    private static final Map<String, ConfigFile> files = new ConcurrentHashMap<>();

    private final String name;
    private final Map<String, Map<String, Entry>> categories = new HashMap<>();
    private final Map<String, List<Entry>> entries = new HashMap<>();
    private final Set<String> ambiguous = ConcurrentHashMap.newKeySet();

    private ConfigFile(String name) {
        this.name = name;
    }

    static ConfigFile of(String name) {
        return files.computeIfAbsent(name, ConfigFile::read);
    }

    private static ConfigFile read(String name) {
        ConfigFile config = new ConfigFile(name);
        File file = new File(Launch.minecraftHome, "config/" + name + ".cfg");
        if (file.isFile()) {
            try {
                config.parse(Files.readAllLines(file.toPath(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                logger().error("Failed to read {}, using default values for its options.", file, e);
            }
        }
        return config;
    }

    Entry find(String category, String name, String type) {
        if (category != null) {
            Entry entry = this.categories
                    .getOrDefault(category.toLowerCase(Locale.ROOT), Collections.emptyMap())
                    .get(name);
            return entry != null && (type == null || type.equals(entry.type)) ? entry : null;
        }
        Entry found = null;
        for (Entry entry : this.entries.getOrDefault(name, Collections.emptyList())) {
            if (type != null && !type.equals(entry.type)) {
                continue;
            }
            if (found == null) {
                found = entry;
            } else {
                if (this.ambiguous.add(name)) {
                    logger().warn("{}.cfg has {} in both {} and {}, using the first.", this.name, name,
                            found.category, entry.category);
                }
                break;
            }
        }
        return found;
    }

    private void parse(List<String> lines) {
        Deque<String> path = new ArrayDeque<>();
        String listType = null, listName = null;
        List<String> items = null;
        boolean primitive = true;
        int depth = 0;
        for (String line : lines) {
            String trimmed = line.trim();
            if (items != null) {
                if (depth == 0 && trimmed.equals(">")) {
                    this.add(new Entry(String.join(".", path), listName, listType, null, items, primitive));
                    items = null;
                } else if (trimmed.equals("{") || trimmed.equals("<") ||
                        depth > 0 && (LIST.matcher(trimmed).matches() || CATEGORY.matcher(trimmed).matches())) {
                    if (depth++ == 0) {
                        items.add(trimmed);
                    }
                    primitive = false;
                } else if (depth > 0) {
                    if (trimmed.equals("}") || trimmed.equals(">")) {
                        depth--;
                    }
                } else if (!trimmed.isEmpty()) {
                    items.add(trimmed);
                }
                continue;
            }
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("~")) {
                continue;
            }
            if (trimmed.equals("}")) {
                path.pollLast();
                continue;
            }
            Matcher matcher;
            if ((matcher = VALUE.matcher(trimmed)).matches()) {
                this.add(new Entry(String.join(".", path), name(matcher, 2), matcher.group(1), matcher.group(4).trim(),
                        null, false));
            } else if ((matcher = LIST.matcher(trimmed)).matches()) {
                listType = matcher.group(1);
                listName = name(matcher, 2);
                items = new ArrayList<>();
                primitive = true;
                depth = 0;
            } else if ((matcher = CATEGORY.matcher(trimmed)).matches()) {
                path.addLast(name(matcher, 1));
            }
        }
    }

    private void add(Entry entry) {
        this.categories.computeIfAbsent(entry.category.toLowerCase(Locale.ROOT), k -> new HashMap<>())
                .putIfAbsent(entry.name, entry);
        this.entries.computeIfAbsent(entry.name, k -> new ArrayList<>()).add(entry);
    }

    private static String name(Matcher matcher, int quoted) {
        String name = matcher.group(quoted);
        return name == null ? matcher.group(quoted + 1) : name;
    }

    private static ILogger logger() {
        return MixinService.getService().getLogger(Tags.MOD_NAME + "|FBAPI");
    }

    static final class Entry {

        private final String category, name, type, value;
        private final List<String> list;
        private final boolean primitiveList;

        private Entry(String category, String name, String type, String value, List<String> list,
                      boolean primitiveList) {
            this.category = category;
            this.name = name;
            this.type = type;
            this.value = value;
            this.list = list;
            this.primitiveList = primitiveList;
        }

        Boolean meets(String condition, String other) {
            switch (condition) {
                case "TRUE":
                case "FALSE":
                    if (this.value == null ||
                            !this.value.equalsIgnoreCase("true") && !this.value.equalsIgnoreCase("false")) {
                        return null;
                    }
                    return Boolean.parseBoolean(this.value) == condition.equals("TRUE");
                case "EQUALS":
                case "NOT_EQUALS": {
                    if (this.value == null) {
                        return null;
                    }
                    BigDecimal number = number(this.value), compared = number(other);
                    boolean equal = number != null && compared != null ?
                            number.compareTo(compared) == 0 : this.value.equals(other);
                    return equal == condition.equals("EQUALS");
                }
                case "GREATER":
                case "GREATER_OR_EQUAL":
                case "LESS":
                case "LESS_OR_EQUAL": {
                    BigDecimal number = this.value == null ? null : number(this.value), compared = number(other);
                    if (number == null || compared == null) {
                        return null;
                    }
                    int comparison = number.compareTo(compared);
                    switch (condition) {
                        case "GREATER":
                            return comparison > 0;
                        case "GREATER_OR_EQUAL":
                            return comparison >= 0;
                        case "LESS":
                            return comparison < 0;
                        default:
                            return comparison <= 0;
                    }
                }
                case "EMPTY":
                case "NOT_EMPTY": {
                    boolean empty;
                    if (this.list != null) {
                        empty = this.list.isEmpty();
                    } else if ("S".equals(this.type)) {
                        empty = this.value.isEmpty();
                    } else {
                        return null;
                    }
                    return empty == condition.equals("EMPTY");
                }
                case "CONTAINS":
                    return this.list == null || !this.primitiveList ? null : this.list.contains(other.trim());
                default:
                    return null;
            }
        }

        private static BigDecimal number(String value) {
            try {
                return new BigDecimal(value.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }

    }

}
