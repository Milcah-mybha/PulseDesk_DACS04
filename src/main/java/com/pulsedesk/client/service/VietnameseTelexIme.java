package com.pulsedesk.client.service;

import javafx.scene.control.IndexRange;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.KeyEvent;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Bộ gõ Tiếng Việt Telex tích hợp sẵn trong ứng dụng JavaFX (độ trễ 0ms).
 * Giải quyết triệt để lỗi JavaFX 17 Linux (XOpenIM) không nhận ibus-unikey trên GNOME Wayland.
 * - Tự động bật mặc định trên Linux, có thể bật/tắt bằng nút VI/EN hoặc phím tắt Alt+V.
 * - Tự bỏ qua khi người dùng đang gõ @username, email, URL, mã đơn hàng hoặc đã có ký tự Unicode từ bộ gõ hệ thống.
 */
public final class VietnameseTelexIme {

    public static final String KEY_TELEX_ENABLED = "pref.telexIme";
    private static final String INSTALLED_KEY = "pulsedesk.telexInstalled";

    private static final String[] BASES_LOWER = {
            "aàáảãạ",
            "ăằắẳẵặ",
            "âầấẩẫậ",
            "eèéẻẽẹ",
            "êềếểễệ",
            "iìíỉĩị",
            "oòóỏõọ",
            "ôồốổỗộ",
            "ơờớởỡợ",
            "uùúủũụ",
            "ưừứửữự",
            "yỳýỷỹỵ"
    };

    private static final int IDX_A = 0;
    private static final int IDX_AW = 1;
    private static final int IDX_AA = 2;
    private static final int IDX_E = 3;
    private static final int IDX_EE = 4;
    private static final int IDX_I = 5;
    private static final int IDX_O = 6;
    private static final int IDX_OO = 7;
    private static final int IDX_OW = 8;
    private static final int IDX_U = 9;
    private static final int IDX_UW = 10;
    private static final int IDX_Y = 11;

    private static final Map<Character, VowelInfo> CHAR_TO_VOWEL = new HashMap<>();
    private static final char[][] LOWER_TABLE = new char[BASES_LOWER.length][6];
    private static final char[][] UPPER_TABLE = new char[BASES_LOWER.length][6];

    private record VowelInfo(int base, int tone, boolean upper) {}

    static {
        for (int b = 0; b < BASES_LOWER.length; b++) {
            String row = BASES_LOWER[b];
            for (int t = 0; t < 6; t++) {
                char lo = row.charAt(t);
                char up = Character.toUpperCase(lo);
                LOWER_TABLE[b][t] = lo;
                UPPER_TABLE[b][t] = up;
                CHAR_TO_VOWEL.put(lo, new VowelInfo(b, t, false));
                CHAR_TO_VOWEL.put(up, new VowelInfo(b, t, true));
            }
        }
    }

    private static final List<Consumer<Boolean>> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile Boolean enabledCache;

    private VietnameseTelexIme() {}

    public static boolean defaultEnabled() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    }

    public static boolean isEnabled() {
        Boolean cached = enabledCache;
        if (cached != null) return cached;
        boolean val = defaultEnabled();
        try {
            val = ServerEndpointConfig.getLocalConfig().getBoolean(KEY_TELEX_ENABLED, val);
        } catch (Exception ignored) {
        }
        enabledCache = val;
        return val;
    }

    public static void setEnabled(boolean enabled) {
        enabledCache = enabled;
        try {
            ServerEndpointConfig.getLocalConfig().set(KEY_TELEX_ENABLED, String.valueOf(enabled));
        } catch (Exception ignored) {
        }
        for (Consumer<Boolean> listener : LISTENERS) {
            try {
                listener.accept(enabled);
            } catch (Exception ignored) {
            }
        }
    }

    public static boolean toggleEnabled() {
        boolean next = !isEnabled();
        setEnabled(next);
        return next;
    }

    public static void addEnabledListener(Consumer<Boolean> listener) {
        if (listener != null) LISTENERS.add(listener);
    }

    public static void removeEnabledListener(Consumer<Boolean> listener) {
        if (listener != null) LISTENERS.remove(listener);
    }

    /**
     * Gắn bộ gõ Telex vào ô nhập liệu JavaFX (bỏ qua PasswordField và không gắn trùng lặp).
     */
    public static void install(TextInputControl control) {
        if (control == null || control instanceof PasswordField) return;
        if (Boolean.TRUE.equals(control.getProperties().get(INSTALLED_KEY))) return;
        control.getProperties().put(INSTALLED_KEY, Boolean.TRUE);

        control.addEventFilter(KeyEvent.KEY_TYPED, event -> {
            if (!isEnabled()) return;
            if (event.isControlDown() || event.isAltDown() || event.isMetaDown()) return;
            String ch = event.getCharacter();
            if (ch == null || ch.length() != 1) return;
            char c = ch.charAt(0);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))) return;

            IndexRange sel = control.getSelection();
            if (sel != null && sel.getLength() > 0) return;

            String text = control.getText();
            if (text == null) text = "";
            int caret = Math.max(0, Math.min(control.getCaretPosition(), text.length()));

            int tokenStart = caret;
            while (tokenStart > 0 && !Character.isWhitespace(text.charAt(tokenStart - 1))) {
                tokenStart--;
            }
            String token = text.substring(tokenStart, caret);
            String replaced = processKey(token, c);
            if (replaced != null) {
                event.consume();
                control.replaceText(tokenStart, caret, replaced);
                control.positionCaret(tokenStart + replaced.length());
            }
        });
    }

    /**
     * Xử lý 1 phím ASCII gõ tiếp sau từ hiện tại.
     * Trả về chuỗi thay thế cho {@code currentWord}, hoặc {@code null} nếu nên chèn ký tự gốc bình thường.
     */
    public static String processKey(String currentWord, char typedChar) {
        if (!((typedChar >= 'a' && typedChar <= 'z') || (typedChar >= 'A' && typedChar <= 'Z'))) {
            return null;
        }
        String word = currentWord == null ? "" : currentWord;
        if (word.length() > 8) return null;
        if (word.startsWith("@")) return null;
        for (int i = 0; i < word.length(); i++) {
            char ch = word.charAt(i);
            if (!isVietnameseLetter(ch)) {
                return null;
            }
        }

        char lower = Character.toLowerCase(typedChar);
        if (lower == 'd') {
            return applyDStroke(word, typedChar);
        }
        if (lower == 'a' || lower == 'e' || lower == 'o') {
            return applyCircumflex(word, lower, typedChar);
        }
        if (lower == 'w') {
            return applyW(word, typedChar);
        }
        int tone = toneFromKey(lower);
        if (tone >= 0) {
            return applyTone(word, tone, typedChar);
        }
        return null;
    }

    private static String applyDStroke(String word, char typedChar) {
        if (word.isEmpty()) return null;
        char[] chars = word.toCharArray();
        // Tìm d / đ đầu từ (cho phép d -> đ ngay cả sau khi đã gõ nguyên âm: duocd -> được)
        for (int i = 0; i < chars.length; i++) {
            char ch = chars[i];
            if (ch == 'd' || ch == 'D') {
                if (i == 0 || !isVowel(chars[i - 1])) {
                    chars[i] = (ch == 'D') ? 'Đ' : 'đ';
                    return new String(chars);
                }
            } else if (ch == 'đ' || ch == 'Đ') {
                if (i == chars.length - 1 || i == 0) {
                    chars[i] = (ch == 'Đ') ? 'D' : 'd';
                    return new String(chars) + typedChar;
                }
            }
        }
        return null;
    }

    private static String applyCircumflex(String word, char lowerKey, char typedChar) {
        if (word.isEmpty()) return null;
        int plainBase = switch (lowerKey) {
            case 'a' -> IDX_A;
            case 'e' -> IDX_E;
            case 'o' -> IDX_O;
            default -> -1;
        };
        int circumBase = switch (lowerKey) {
            case 'a' -> IDX_AA;
            case 'e' -> IDX_EE;
            case 'o' -> IDX_OO;
            default -> -1;
        };

        char[] chars = word.toCharArray();
        for (int i = chars.length - 1; i >= 0; i--) {
            VowelInfo v = CHAR_TO_VOWEL.get(chars[i]);
            if (v == null) continue;
            if (v.base() == plainBase) {
                chars[i] = compose(circumBase, v.tone(), v.upper());
                return repositionToneIfNeeded(new String(chars));
            }
            if (v.base() == circumBase) {
                // Undo circumflex -> double vowel
                chars[i] = compose(plainBase, v.tone(), v.upper());
                return new String(chars) + typedChar;
            }
        }
        return null;
    }

    private static String applyW(String word, char typedChar) {
        if (word.isEmpty()) {
            return Character.isUpperCase(typedChar) ? "Ư" : "ư";
        }
        char[] chars = word.toCharArray();

        // 1. Kiểm tra cụm đôi uo / ươ -> chuyển/hoàn tác cả cụm (duocw -> dươc, nguoiw -> ngươi)
        for (int i = chars.length - 2; i >= 0; i--) {
            VowelInfo v1 = CHAR_TO_VOWEL.get(chars[i]);
            VowelInfo v2 = CHAR_TO_VOWEL.get(chars[i + 1]);
            if (v1 == null || v2 == null) continue;
            if (v1.base() == IDX_U && v2.base() == IDX_O) {
                int tone = v1.tone() != 0 ? v1.tone() : v2.tone();
                chars[i] = compose(IDX_UW, 0, v1.upper());
                chars[i + 1] = compose(IDX_OW, tone, v2.upper());
                return new String(chars);
            }
            if (v1.base() == IDX_UW && v2.base() == IDX_OW) {
                int tone = v1.tone() != 0 ? v1.tone() : v2.tone();
                chars[i] = compose(IDX_U, 0, v1.upper());
                chars[i + 1] = compose(IDX_O, tone, v2.upper());
                return new String(chars) + typedChar;
            }
        }

        // 2. Đơn âm a->ă, o->ơ, u->ư (hoặc hoàn tác nếu đã mang dấu)
        int[] vowelIndices = eligibleVowelIndices(chars);
        for (int k = vowelIndices.length - 1; k >= 0; k--) {
            int idx = vowelIndices[k];
            VowelInfo v = CHAR_TO_VOWEL.get(chars[idx]);
            if (v == null) continue;
            if (v.base() == IDX_A) {
                chars[idx] = compose(IDX_AW, v.tone(), v.upper());
                return new String(chars);
            }
            if (v.base() == IDX_O) {
                chars[idx] = compose(IDX_OW, v.tone(), v.upper());
                return new String(chars);
            }
            if (v.base() == IDX_U) {
                chars[idx] = compose(IDX_UW, v.tone(), v.upper());
                return new String(chars);
            }
            if (v.base() == IDX_AW) {
                chars[idx] = compose(IDX_A, v.tone(), v.upper());
                return new String(chars) + typedChar;
            }
            if (v.base() == IDX_OW) {
                chars[idx] = compose(IDX_O, v.tone(), v.upper());
                return new String(chars) + typedChar;
            }
            if (v.base() == IDX_UW) {
                chars[idx] = compose(IDX_U, v.tone(), v.upper());
                return new String(chars) + typedChar;
            }
        }

        // 3. Nếu chưa có nguyên âm nào (vd: "tw", "lw") -> chèn ư
        if (vowelIndices.length == 0) {
            return word + (Character.isUpperCase(typedChar) ? 'Ư' : 'ư');
        }
        return null;
    }

    private static String applyTone(String word, int newTone, char typedChar) {
        if (word.isEmpty()) return null;
        char[] chars = word.toCharArray();
        int[] vowels = eligibleVowelIndices(chars);
        if (vowels.length == 0) return null;

        // Tìm dấu thanh hiện tại của từ
        int existingTone = 0;
        for (int idx : vowels) {
            VowelInfo v = CHAR_TO_VOWEL.get(chars[idx]);
            if (v != null && v.tone() != 0) {
                existingTone = v.tone();
                break;
            }
        }

        if (newTone == 0) {
            if (existingTone == 0) return null;
            stripTones(chars);
            return new String(chars);
        }

        if (existingTone == newTone) {
            stripTones(chars);
            return new String(chars) + typedChar;
        }

        stripTones(chars);
        int targetIdx = pickToneTargetIndex(chars, vowels);
        VowelInfo tv = CHAR_TO_VOWEL.get(chars[targetIdx]);
        chars[targetIdx] = compose(tv.base(), newTone, tv.upper());
        return new String(chars);
    }

    private static String repositionToneIfNeeded(String word) {
        char[] chars = word.toCharArray();
        int[] vowels = eligibleVowelIndices(chars);
        if (vowels.length == 0) return word;
        int tone = 0;
        for (int idx : vowels) {
            VowelInfo v = CHAR_TO_VOWEL.get(chars[idx]);
            if (v != null && v.tone() != 0) {
                tone = v.tone();
                break;
            }
        }
        if (tone == 0) return word;
        stripTones(chars);
        int target = pickToneTargetIndex(chars, vowels);
        VowelInfo tv = CHAR_TO_VOWEL.get(chars[target]);
        chars[target] = compose(tv.base(), tone, tv.upper());
        return new String(chars);
    }

    private static int pickToneTargetIndex(char[] chars, int[] vowels) {
        // 1. Ưu tiên nguyên âm có mũ/râu/trăng cuối cùng (tiếng, việt, được, người, muốn...)
        for (int k = vowels.length - 1; k >= 0; k--) {
            VowelInfo v = CHAR_TO_VOWEL.get(chars[vowels[k]]);
            if (v != null && isShapedBase(v.base())) {
                return vowels[k];
            }
        }
        // 2. Một nguyên âm
        if (vowels.length == 1) {
            return vowels[0];
        }
        // 3. Hai nguyên âm: có phụ âm cuối -> âm thứ 2 (toán, hoàn); âm tiết mở -> âm thứ 1 (của, chào, hòa)
        if (vowels.length == 2) {
            boolean hasCoda = vowels[1] < chars.length - 1;
            return hasCoda ? vowels[1] : vowels[0];
        }
        // 4. Từ 3 nguyên âm trở lên -> âm giữa (khuya, ngoại, huyền)
        return vowels[1];
    }

    private static int[] eligibleVowelIndices(char[] chars) {
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < chars.length; i++) {
            if (isVowel(chars[i])) {
                list.add(i);
            }
        }
        if (list.size() >= 2) {
            int first = list.get(0);
            if (first > 0) {
                char prev = Character.toLowerCase(chars[first - 1]);
                VowelInfo fv = CHAR_TO_VOWEL.get(chars[first]);
                if (prev == 'q' && fv != null && fv.base() == IDX_U) {
                    list.remove(0);
                } else if (prev == 'g' && fv != null && fv.base() == IDX_I) {
                    list.remove(0);
                }
            }
        }
        return list.stream().mapToInt(Integer::intValue).toArray();
    }

    private static void stripTones(char[] chars) {
        for (int i = 0; i < chars.length; i++) {
            VowelInfo v = CHAR_TO_VOWEL.get(chars[i]);
            if (v != null && v.tone() != 0) {
                chars[i] = compose(v.base(), 0, v.upper());
            }
        }
    }

    private static boolean isShapedBase(int base) {
        return base == IDX_AW || base == IDX_AA || base == IDX_EE
                || base == IDX_OO || base == IDX_OW || base == IDX_UW;
    }

    private static boolean isVowel(char c) {
        return CHAR_TO_VOWEL.containsKey(c);
    }

    private static boolean isVietnameseLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || c == 'đ' || c == 'Đ' || CHAR_TO_VOWEL.containsKey(c);
    }

    private static char compose(int base, int tone, boolean upper) {
        return upper ? UPPER_TABLE[base][tone] : LOWER_TABLE[base][tone];
    }

    private static int toneFromKey(char lower) {
        return switch (lower) {
            case 'f' -> 1; // huyền
            case 's' -> 2; // sắc
            case 'r' -> 3; // hỏi
            case 'x' -> 4; // ngã
            case 'j' -> 5; // nặng
            case 'z' -> 0; // xóa dấu
            default -> -1;
        };
    }
}
