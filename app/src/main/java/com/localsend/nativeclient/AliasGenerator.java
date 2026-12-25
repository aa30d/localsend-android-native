package com.localsend.nativeclient;

import java.util.Random;

/**
 * Device names exactly like the official LocalSend app ("Nice Mango", "Clever Peach"…):
 * a port of app/lib/util/alias_generator.dart with the English word lists from
 * app/assets/i18n/en.json (aliasGenerator.adjectives / fruits, combination "{adjective} {fruit}").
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

    private static final Random RANDOM = new Random();

    private AliasGenerator() { }

    public static String generate() {
        return generate(RANDOM);
    }

    static String generate(Random r) {
        return ADJECTIVES[r.nextInt(ADJECTIVES.length)] + " " + FRUITS[r.nextInt(FRUITS.length)];
    }
}
