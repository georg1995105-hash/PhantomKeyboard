package pro.veor.phantom.keyboard;

import java.util.Locale;

final class DictatedTail {
        // Voice payload only. No change to native/manual key handling or editor
        // text outside this session's own verified composing range.
        private static boolean questionMark(int cp) {
            if (cp == '?') return true;
            if (cp < 128 || Character.isLetterOrDigit(cp)) return false;
            // Keep an explicit list for familiar variants and Android/JDK
            // Unicode version differences; names cover the rest (e.g. ❓, ⁉).
            switch (cp) {
                case 0x00bf: case 0x037e: case 0x055e: case 0x061f:
                case 0x1367: case 0x1945: case 0x203d: case 0x2047:
                case 0x2048: case 0x2049: case 0x2753: case 0x2754:
                case 0x2e18: case 0x2e2e: case 0x2e54: case 0xa60f:
                case 0xa6f7: case 0xfe16: case 0xfe56: case 0xff1f:
                case 0x1e95f: return true;
                default:
                    String name = Character.getName(cp);
                    return name != null && ((name.contains("QUESTION") && name.contains("MARK")) ||
                            name.contains("INTERROBANG"));
            }
        }

        static String noQuestions(String raw) {
            int length = raw.length();
            StringBuilder out = null;
            for (int i = 0; i < length;) {
                int cp = raw.codePointAt(i), next = i + Character.charCount(cp);
                if (!questionMark(cp)) {
                    if (out != null) out.appendCodePoint(cp);
                    i = next;
                    continue;
                }
                if (out == null) out = new StringBuilder(length).append(raw, 0, i);
                // Discard adjacent variation selectors and question symbols;
                // preserve an actual word boundary without merging two words.
                while (next < length) {
                    int n = raw.codePointAt(next);
                    if (!questionMark(n) && n != 0xfe0e && n != 0xfe0f) break;
                    next += Character.charCount(n);
                }
                if (out.length() != 0 && next < length &&
                        Character.isLetterOrDigit(out.codePointBefore(out.length())) &&
                        Character.isLetterOrDigit(raw.codePointAt(next))) out.append(' ');
                i = next;
            }
            return out == null ? raw : out.toString();
        }


        private static boolean mark(char c) {
            return ".?!,;:\u2026\u3002\uff01\uff1f".indexOf(c) >= 0;
        }
        private static int cut(String s) {
            int n=s.length();
            while(n>0 && (mark(s.charAt(n-1)) || Character.isWhitespace(s.charAt(n-1)))) n--;
            return n;
        }
        /** A single tentative lexical item is not an utterance. Keep it out of the
         * editor until the full-segment decode, even when it is a plausible word.
         * This gate is independent of language, vocabulary and volume. Compound
         * tokens such as Wi-Fi or veor.pro remain single items. */
        static boolean hasMultiwordDraft(String s) {
            if (s == null) return false;
            boolean found = false, inToken = false;
            for (int i = 0; i < s.length();) {
                int cp = s.codePointAt(i);
                i += Character.charCount(cp);
                if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) { inToken = false; continue; }
                if (!Character.isLetterOrDigit(cp) || inToken) continue;
                if (found) return true;
                found = true; inToken = true;
            }
            return false;
        }
        static String words(String raw) {
            String s=noQuestions(raw).trim();
            int n=cut(s);
            for (int i=0; i<n; ) {
                int cp=s.codePointAt(i);
                if (Character.isLetterOrDigit(cp)) return s.substring(0,n);
                i+=Character.charCount(cp);
            }
            return "";
        }
        // Keep real sentence boundaries when further speech arrives, never add one at Stop.
        static String pending(String raw) {
            String s=noQuestions(raw).trim();
            int n=cut(s);
            if (n==0 || n==s.length()) return "";
            // Carry a single ordinary separator only. Never turn a pause into an exclamation.
            String suffix = s.substring(n).trim();
            return ".".equals(suffix) || ",".equals(suffix) ? suffix : "";
        }
        // Only a whole, explicitly phrased command; never substitute words inside ordinary speech.
        static String command(String core) {
            String x=core.toLowerCase(java.util.Locale.ROOT);
            switch(x) {
                // Dictated question symbols are disabled; preserve these words literally.
                case "поставь восклицательный знак": return "!";
                case "поставь точку": return ".";
                case "поставь запятую": return ",";
                case "поставь двоеточие": return ":";
                case "поставь точку с запятой": return ";";
                case "поставь многоточие": return "…";
                default: return "";
            }
        }
        static boolean continues(Object previousEditor,Object previousConnection,int end,int oldType,int oldField,
                Object editor,Object connection,int cursor,int type,int field) {
            return previousEditor!=null && previousEditor==editor && previousConnection!=null &&
                    previousConnection==connection && end>0 && end==cursor && oldType==type && oldField==field;
        }
        static String resumed(boolean join, boolean first, String addition) {
            if (!join || !first || addition.isEmpty()) return addition;
            // Explicit punctuation commands attach to the previous word. A blank
            // session never inserts a separator. Manual key/edit text is not read.
            int cp=addition.codePointAt(0);
            return Character.isLetterOrDigit(cp) || cp=='«' || cp=='“' || cp=='(' ?
                    " "+addition : addition;
        }
        static String addition(boolean hasPrior,String previousAuto,String core,String cmd) {
            if (core.isEmpty()) return "";
            if (!cmd.isEmpty()) return noQuestions(cmd);
            return noQuestions((hasPrior ? previousAuto+" " : "")+core);
        }
    }
