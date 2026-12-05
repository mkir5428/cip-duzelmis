package com.asistan.cip;

import java.util.Arrays;
import java.util.List;

final class DeviceActionExecutor {
    private DeviceActionExecutor() {
    }

    static List<String> contactSearchNames(String requestedName) {
        String normalized = WakeCommandParser.normalize(requestedName);
        switch (normalized) {
            case "annem":
            case "annemi":
            case "anneme":
            case "annemin":
            case "anne":
                return Arrays.asList("anne", "annem");
            case "mom":
            case "mother":
            case "mama":
                return Arrays.asList("mom", "mother", "mama", "anne", "annem");
            case "babam":
            case "babami":
            case "babaya":
            case "baba":
                return Arrays.asList("baba", "babam");
            case "dad":
            case "father":
                return Arrays.asList("dad", "father", "baba", "babam");
            default:
                return Arrays.asList(normalized);
        }
    }

    static boolean matchesContact(String requestedName, String contactName) {
        String normalizedContact = WakeCommandParser.normalize(contactName);
        for (String query : contactSearchNames(requestedName)) {
            if (normalizedContact.contains(query)) {
                return true;
            }
        }
        return false;
    }

    static String mapsLink(double latitude, double longitude) {
        return "https://maps.google.com/?q=" + latitude + "," + longitude;
    }

}
