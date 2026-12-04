package com.asistan.cip;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class DeviceCommandRouter {
    enum Action {
        OPEN_FILE,
        CREATE_CALENDAR_EVENT,
        PICK_PHONE_TO_CALL,
        PICK_PHONE_FOR_SMS,
        DIAL_NUMBER,
        COMPOSE_SMS,
        OPEN_APP,
        WEB_SEARCH,
        OPEN_NAVIGATION,
        PLAY_MUSIC
    }

    static final class Result {
        final Action action;
        final String phoneNumber;
        final String payload;

        private Result(Action action, String phoneNumber, String payload) {
            this.action = action;
            this.phoneNumber = phoneNumber;
            this.payload = payload;
        }
    }

    private static final Pattern DIAL_COMMAND =
            Pattern.compile("^(?:ara|numarayi ara|numarayı ara)\\s+(\\+?[0-9][0-9\\s()-]{4,})$");
    private static final Pattern SMS_COMMAND =
            Pattern.compile("^sms\\s+(\\+?[0-9][0-9\\s()-]{4,})$");
    private static final Pattern SMS_WITH_TEXT_COMMAND =
            Pattern.compile("^sms\\s+(\\+?[0-9][0-9\\s()-]{4,})\\s+(.+)$", Pattern.CASE_INSENSITIVE);

    private DeviceCommandRouter() {
    }

    static Result route(String input) {
        String command = WakeCommandParser.normalize(input);
        if (command.equals("dosya sec") || command.equals("dosyalarimi ac")) {
            return new Result(Action.OPEN_FILE, null, null);
        }
        if (command.equals("takvim etkinligi olustur") || command.equals("takvime etkinlik ekle")) {
            return new Result(Action.CREATE_CALENDAR_EVENT, null, null);
        }
        if (command.equals("kisiyi ara") || command.equals("birini ara")) {
            return new Result(Action.PICK_PHONE_TO_CALL, null, null);
        }
        if (command.equals("sms gonder") || command.equals("mesaj gonder")) {
            return new Result(Action.PICK_PHONE_FOR_SMS, null, null);
        }

        String normalizedInput = input.toLowerCase(Locale.ROOT);
        Matcher dial = DIAL_COMMAND.matcher(normalizedInput);
        if (dial.matches()) {
            return new Result(Action.DIAL_NUMBER, dial.group(1).replaceAll("[^+0-9]", ""), null);
        }
        Matcher sms = SMS_COMMAND.matcher(normalizedInput);
        if (sms.matches()) {
            return new Result(Action.COMPOSE_SMS, sms.group(1).replaceAll("[^+0-9]", ""), null);
        }
        Matcher smsWithText = SMS_WITH_TEXT_COMMAND.matcher(normalizedInput);
        if (smsWithText.matches()) {
            String number = smsWithText.group(1).replaceAll("[^+0-9]", "");
            String message = smsWithText.group(2).trim();
            if (number.length() >= 5 && !message.isEmpty()) {
                return new Result(Action.COMPOSE_SMS, number, message);
            }
        }

        String search = afterPrefix(command,
                "webde ara ", "internette ara ", "google da ara ", "arama yap ");
        if (search != null) {
            return new Result(Action.WEB_SEARCH, null, search);
        }

        String navigation = afterPrefix(command,
                "yol tarifi ", "navigasyon ", "haritalarda yol tarifi ",
                "haritaya yol tarifi ");
        if (navigation != null) {
            return new Result(Action.OPEN_NAVIGATION, null, navigation);
        }
        if (command.equals("haritalari ac") || command.equals("harita ac")) {
            return new Result(Action.OPEN_NAVIGATION, null, "");
        }

        String music = afterPrefix(command,
                "muzik ac ", "sarki ac ", "spotify da ac ", "youtube muzikte ac ");
        if (music != null) {
            return new Result(Action.PLAY_MUSIC, null, music);
        }
        if (command.equals("muzik ac") || command.equals("muzigi ac")) {
            return new Result(Action.PLAY_MUSIC, null, "");
        }

        String app = afterPrefix(command, "uygulama ac ", "uygulamayi ac ", "programi ac ");
        if (app != null) {
            return new Result(Action.OPEN_APP, null, app);
        }
        if (command.endsWith(" uygulamasini ac") || command.endsWith(" uygulamasi ac")) {
            String suffix = command.endsWith(" uygulamasini ac")
                    ? " uygulamasini ac" : " uygulamasi ac";
            String appName = command.substring(0, command.length() - suffix.length()).trim();
            if (!appName.isEmpty()) {
                return new Result(Action.OPEN_APP, null, appName);
            }
        }
        return null;
    }

    private static String afterPrefix(String input, String... prefixes) {
        for (String prefix : prefixes) {
            if (input.startsWith(prefix)) {
                String result = input.substring(prefix.length()).trim();
                if (!result.isEmpty()) {
                    return result;
                }
            }
        }
        return null;
    }
}
