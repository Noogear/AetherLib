package com.aether.dialog;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class InlineClickTagResolver {
    private static final String PREFIX = "<dialog_click:";
    private static final String CLOSE = "</dialog_click>";
    private static final Pattern ACTION = Pattern.compile("^([a-zA-Z0-9_.:-]+)(?:\\s+(.*))?$");

    static String prepare(String markup) {
        if (markup == null || !markup.contains(PREFIX)) return markup;
        StringBuilder out = new StringBuilder(markup.length() + 16);
        int cursor = 0;
        int len = markup.length();
        while (cursor < len) {
            int start = markup.indexOf(PREFIX, cursor);
            if (start < 0) {
                out.append(markup, cursor, len);
                break;
            }
            out.append(markup, cursor, start);
            int end = findTagEnd(markup, start);
            if (end < 0) {
                out.append(markup, start, len);
                break;
            }
            String inner = markup.substring(start + PREFIX.length(), end);
            int pipe = findUnquotedPipe(inner);
            String head = (pipe >= 0 ? inner.substring(0, pipe) : inner).strip();
            Matcher matcher = ACTION.matcher(head);
            if (!matcher.matches()) {
                out.append(markup, start, end + 1);
                cursor = end + 1;
                continue;
            }
            String action = matcher.group(1);
            String argument = matcher.group(2) == null ? "" : matcher.group(2).strip();
            if (pipe >= 0) {
                String label = inner.substring(pipe + 1);
                out.append("<dialog_click:").append(quote(action)).append(':')
                        .append(quote(argument)).append(':').append(quote(label)).append('>');
            } else if (markup.indexOf(CLOSE, end + 1) >= 0) {
                out.append("<dialog_click:").append(quote(action)).append(':')
                        .append(quote(argument)).append('>');
            } else {
                out.append("<dialog_click:").append(quote(action)).append(':')
                        .append(quote(argument)).append(':').append(quote(action)).append('>');
            }
            cursor = end + 1;
        }
        return out.toString();
    }

    static List<String> extractActionIds(String markup) {
        if (markup == null || !markup.contains(PREFIX)) return List.of();
        List<String> ids = new ArrayList<>();
        int cursor = 0;
        while (cursor < markup.length()) {
            int start = markup.indexOf(PREFIX, cursor);
            if (start < 0) break;
            int end = findTagEnd(markup, start);
            if (end < 0) break;
            String inner = markup.substring(start + PREFIX.length(), end);
            int pipe = findUnquotedPipe(inner);
            String head = (pipe >= 0 ? inner.substring(0, pipe) : inner).strip();
            Matcher matcher = ACTION.matcher(head);
            if (matcher.matches()) ids.add(matcher.group(1));
            cursor = end + 1;
        }
        return ids;
    }

    private static int findTagEnd(String s, int openIdx) {
        char quote = 0;
        int nested = 0;
        for (int i = openIdx + PREFIX.length(); i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) { i++; continue; }
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '<') {
                nested++;
            } else if (c == '>') {
                if (nested == 0) return i;
                nested--;
            }
        }
        return -1;
    }

    private static int findUnquotedPipe(String s) {
        char quote = 0;
        int nested = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) { i++; continue; }
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '<') {
                nested++;
            } else if (c == '>') {
                if (nested > 0) nested--;
            } else if (c == '|' && nested == 0) {
                return i;
            }
        }
        return -1;
    }

    private static String quote(String value) { return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"; }

    private InlineClickTagResolver() {}
}
