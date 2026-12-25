package com.localsend.nativeclient;

import java.util.Random;

/**
 * Device names exactly like the official LocalSend app ("Nice Mango", "Clever Peach"…):
 * a port of app/lib/util/alias_generator.dart with the word lists from the official
 * translations app/assets/i18n/{en,fa}.json (aliasGenerator.adjectives / fruits / combination).
 * English: "{adjective} {fruit}"; Persian: "{fruit} {adjective}" (the adjective comes last).
 */
public final class AliasGenerator {

    static final String[] ADJECTIVES = {
            "Adorable", "Beautiful", "Big", "Bright", "Clean", "Clever", "Cool", "Cute", "Cunning",
            "Determined", "Energetic", "Efficient", "Fantastic", "Fast", "Fine", "Fresh", "Good",
            "Gorgeous", "Great", "Handsome", "Hot", "Kind", "Lovely", "Mystic", "Neat", "Nice",
            "Patient", "Pretty", "Powerful", "Rich", "Secret", "Smart", "Solid", "Special",
            "Strategic", "Strong", "Tidy", "Wise",
    };

    static final String[] FRUITS = {
            "Apple", "Avocado", "Banana", "Blackberry", "Blueberry", "Broccoli", "Carrot", "Cherry",
            "Coconut", "Grape", "Lemon", "Lettuce", "Mango", "Melon", "Mushroom", "Onion", "Orange",
            "Papaya", "Peach", "Pear", "Pineapple", "Potato", "Pumpkin", "Raspberry", "Strawberry",
            "Tomato",
    };

    /** fa.json: aliasGenerator.adjectives (same order as English, may repeat words). */
    static final String[] ADJECTIVES_FA = {
            "ستودنی", "زیبا", "بزرگ", "درخشان", "تمیز", "باهوش", "باحال", "بامزه", "زرنگ", "مصمم",
            "پرانرژی", "چابک", "شگفت‌انگیز", "سریع", "شایسته", "سرحال", "خوب", "دلنشین", "باشکوه",
            "خوش‌تیپ", "جذاب", "مهربون", "دوست‌داشتنی", "رازآلود", "بی‌نظیر", "مودب", "صبور",
            "زیبا", "نیرومند", "مایه‌دار", "اسرارآمیز", "باهوش", "سرسخت", "خاص", "خوش‌فکر",
            "قدرتمند", "منظم", "خردمند",
    };

    /** fa.json: aliasGenerator.fruits. */
    static final String[] FRUITS_FA = {
            "سیب", "آووکادو", "موز", "توت", "بلوبری", "کلم", "هویج", "گیلاس", "نارگیل", "انگور",
            "لیمو", "کاهو", "انبه", "خربزه", "قارچ", "پیاز", "پرتقال", "پاپایا", "هلو", "گلابی",
            "آناناس", "سیب‌زمینی", "کدوتنبل", "تمشک", "توت‌فرنگی", "گوجه",
    };

    private static final Random RANDOM = new Random();

    private AliasGenerator() { }

    /** A name in the current UI language. */
    public static String generate() {
        return generate(RANDOM, L.language());
    }

    static String generate(Random r) {
        return generate(r, "en");
    }

    static String generate(Random r, String language) {
        if ("fa".equals(language)) {
            // fa.json combination: "{fruit} {adjective}"
            return FRUITS_FA[r.nextInt(FRUITS_FA.length)] + " " + ADJECTIVES_FA[r.nextInt(ADJECTIVES_FA.length)];
        }
        return ADJECTIVES[r.nextInt(ADJECTIVES.length)] + " " + FRUITS[r.nextInt(FRUITS.length)];
    }
}
