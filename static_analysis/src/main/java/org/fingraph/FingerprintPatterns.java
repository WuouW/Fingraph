package org.fingraph;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fingerprint-related file / command rules shared by the static filter and
 * the dynamic Python filter (see {@code fp_file_cmd_patterns.json}).
 *
 * <p>The rules are intentionally lenient: a well-known path, any path under a
 * fingerprint-related directory, a device-id-like file name, a device-info
 * command or a generic tool whose argument points at such a path all count.
 */
public final class FingerprintPatterns {

    private static final String DEFAULT_RESOURCE = "/fp_file_cmd_patterns.json";
    private static final String DEFAULT_FILE = "fp_file_cmd_patterns.json";
    private static final String ENV_PROPERTY = "fp.filecmd.patterns";

    private static final Pattern TOKEN =
            Pattern.compile("\"([^\"]*)\"|'([^']*)'|(\\S+)");

    private static final FingerprintPatterns INSTANCE = new FingerprintPatterns();

    private final Set<String> fileExact = new HashSet<>();
    private final List<String> filePrefix = new ArrayList<>();
    private final List<String> fileContains = new ArrayList<>();
    private final List<Pattern> fileRegex = new ArrayList<>();
    private final Set<String> commandAlways = new HashSet<>();
    private final Set<String> commandConditional = new HashSet<>();
    private final List<String> commandContains = new ArrayList<>();
    private final List<String> propertyPrefix = new ArrayList<>();
    private final Set<String> shellWrappers = new HashSet<>();
    private final Set<String> fileSignatures = new HashSet<>();
    private final Set<String> commandSignatures = new HashSet<>();
    private boolean loaded;

    private FingerprintPatterns() {
        JsonNode root = loadRoot();
        if (root == null) {
            System.err.println("[FingerprintPatterns] " + DEFAULT_FILE
                    + " not found; falling back to class-name heuristics");
            return;
        }
        readSet(root, "file_exact", fileExact);
        filePrefix.addAll(readList(root, "file_prefix"));
        fileContains.addAll(readList(root, "file_contains"));
        for (String raw : readList(root, "file_regex")) {
            try {
                fileRegex.add(Pattern.compile(raw, Pattern.CASE_INSENSITIVE));
            } catch (RuntimeException e) {
                System.err.println("[FingerprintPatterns] bad regex: " + raw);
            }
        }
        readSet(root, "command_always", commandAlways);
        readSet(root, "command_conditional", commandConditional);
        commandContains.addAll(readList(root, "command_contains"));
        propertyPrefix.addAll(readList(root, "property_prefix"));
        readSet(root, "shell_wrappers", shellWrappers);
        readSignatureSet(root, "file_source_signatures", fileSignatures);
        readSignatureSet(root, "command_source_signatures", commandSignatures);
        loaded = true;
    }

    public static FingerprintPatterns get() {
        return INSTANCE;
    }

    // ------------------------------------------------------------------ //
    // JSON loading
    // ------------------------------------------------------------------ //
    private static JsonNode loadRoot() {
        ObjectMapper mapper = new ObjectMapper();
        try {
            InputStream in = FingerprintPatterns.class.getResourceAsStream(DEFAULT_RESOURCE);
            if (in != null) {
                try (InputStream stream = in) {
                    return mapper.readTree(stream);
                }
            }
            String path = System.getProperty(ENV_PROPERTY, DEFAULT_FILE);
            File file = new File(path);
            if (!file.isFile()) {
                file = new File(System.getProperty("user.dir"), DEFAULT_FILE);
            }
            if (file.isFile()) {
                return mapper.readTree(file);
            }
        } catch (Exception e) {
            System.err.println("[FingerprintPatterns] failed to load rules: " + e);
        }
        return null;
    }

    private static void readSet(JsonNode root, String key, Set<String> out) {
        for (String value : readList(root, key)) {
            out.add(norm(value));
        }
    }

    private static void readSignatureSet(JsonNode root, String key, Set<String> out) {
        for (String value : readList(root, key)) {
            out.add(normSignature(value));
        }
    }

    private static List<String> readList(JsonNode root, String key) {
        JsonNode node = root.get(key);
        if (node == null || !node.isArray()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode item : node) {
            if (item != null && !item.isNull()) {
                out.add(item.asText());
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ //
    // Normalisation
    // ------------------------------------------------------------------ //
    private static String norm(String text) {
        if (text == null) {
            return "";
        }
        String s = text.trim();
        if (s.length() >= 2
                && ((s.startsWith("\"") && s.endsWith("\""))
                || (s.startsWith("'") && s.endsWith("'")))) {
            s = s.substring(1, s.length() - 1);
        }
        s = s.replace("\\\\", "/").replace('\\', '/');
        s = s.toLowerCase(Locale.ROOT);
        if (s.startsWith("file://")) {
            s = s.substring("file://".length());
        }
        return s;
    }

    private static String normSignature(String signature) {
        return signature == null ? "" : signature.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static String basename(String token) {
        String t = token.replace('\\', '/');
        int idx = t.lastIndexOf('/');
        return (idx >= 0 ? t.substring(idx + 1) : t).toLowerCase(Locale.ROOT);
    }

    private static List<String> tokenize(String command) {
        List<String> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(command.replace('[', ' ').replace(']', ' ').replace(',', ' '));
        while (m.find()) {
            String token = m.group(1) != null ? m.group(1)
                    : m.group(2) != null ? m.group(2) : m.group(3);
            if (token != null && !token.isEmpty()) {
                out.add(token);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ //
    // Source-signature classification
    // ------------------------------------------------------------------ //
    public boolean isFileSignature(String signature) {
        String key = normSignature(signature);
        if (loaded) {
            return fileSignatures.contains(key);
        }
        return key.contains("java.io.fileinputstream")
                || key.contains("java.io.filereader")
                || key.contains("java.io.bufferedreader")
                || key.contains("java.io.randomaccessfile")
                || key.contains("java.io.datainputstream")
                || key.contains("java.io.inputstreamreader")
                || key.contains("java.util.scanner")
                || key.contains("java.nio.file.files")
                || key.contains("android.content.res.assetmanager")
                || key.contains("android.content.res.resources")
                || key.contains("openfileinput");
    }

    public boolean isCommandSignature(String signature) {
        String key = normSignature(signature);
        if (loaded) {
            return commandSignatures.contains(key);
        }
        return key.contains("java.lang.runtime:java.lang.processexec")
                || key.contains("java.lang.processbuilder")
                || key.contains("java.lang.process:java.io.inputstream");
    }

    public boolean isFileOrCommandSignature(String signature) {
        return isFileSignature(signature) || isCommandSignature(signature);
    }

    // ------------------------------------------------------------------ //
    // File matching
    // ------------------------------------------------------------------ //
    public boolean isFingerprintFile(String path) {
        String p = norm(path);
        if (p.isEmpty()) {
            return false;
        }
        if (fileExact.contains(p)) {
            return true;
        }
        for (String prefix : filePrefix) {
            if (p.startsWith(prefix)) {
                return true;
            }
        }
        for (String needle : fileContains) {
            if (p.contains(needle)) {
                return true;
            }
        }
        for (Pattern pattern : fileRegex) {
            if (pattern.matcher(p).find()) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ //
    // Command matching
    // ------------------------------------------------------------------ //
    public boolean isFingerprintCommand(String command) {
        if (command == null) {
            return false;
        }
        String raw = command.trim();
        if (raw.isEmpty()) {
            return false;
        }
        String low = norm(raw.replace('[', ' ').replace(']', ' ').replace(',', ' '));
        for (String needle : commandContains) {
            if (low.contains(needle)) {
                return true;
            }
        }

        List<String> tokens = tokenize(raw);
        if (tokens.isEmpty()) {
            return false;
        }
        for (String token : tokens) {
            if (token.startsWith("-")) {
                continue;
            }
            if (isFingerprintFile(token) || isPropertyLike(token)) {
                return true;
            }
        }

        String program = program(tokens);
        if (commandAlways.contains(program)) {
            return true;
        }
        if (commandConditional.contains(program)) {
            for (int i = 1; i < tokens.size(); i++) {
                String token = tokens.get(i);
                if (token.startsWith("-")) {
                    continue;
                }
                if (isFingerprintFile(token) || isPropertyLike(token)) {
                    return true;
                }
            }
            return false;
        }
        if (shellWrappers.contains(program)) {
            List<String> rest = stripWrapper(tokens);
            return !rest.isEmpty() && isFingerprintCommand(String.join(" ", rest));
        }
        return false;
    }

    private boolean isPropertyLike(String token) {
        String t = norm(token);
        for (String prefix : propertyPrefix) {
            if (t.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static String program(List<String> tokens) {
        for (String token : tokens) {
            if (token.startsWith("-") || token.contains("=")) {
                continue;
            }
            return basename(token);
        }
        return "";
    }

    private static List<String> stripWrapper(List<String> tokens) {
        int i = 0;
        int n = tokens.size();
        while (i < n && (tokens.get(i).startsWith("-") || tokens.get(i).contains("="))) {
            i++;
        }
        if (i < n) {
            i++; // the wrapper itself
        }
        List<String> rest = new ArrayList<>();
        while (i < n) {
            String token = tokens.get(i++);
            if (token.startsWith("-")) {
                continue;
            }
            if (token.contains("=") && !token.startsWith("/")) {
                continue;
            }
            rest.add(token);
        }
        return rest;
    }
}
