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
        CALL_CONTACT,
        SMS_CONTACT,
        SHARE_LOCATION,
        SEND_LOCATION_TO_CONTACT,
        OPEN_APP,
        WEB_SEARCH,
        OPEN_NAVIGATION,
        PLAY_MUSIC
    }

    static final class Result {
        final Action action;
        final String phoneNumber;
        final String recipient;
        final String payload;

        Result(Action action, String phoneNumber, String recipient, String payload) {
            this.action = action;
            this.phoneNumber = phoneNumber;
            this.recipient = recipient;
            this.payload = payload;
        }
    }

    private static final Pattern DIAL_COMMAND =
            Pattern.compile("^(?:ara|numarayi ara|numarayı ara)\\s+(\\+?[0-9][0-9\\s()-]{4,})$",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SMS_COMMAND =
            Pattern.compile("^sms\\s+(\\+?[0-9][0-9\\s()-]{4,})(?:\\s+(.+))?$",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SMS_NUMBER_WITH_TEXT_COMMAND =
            Pattern.compile("^sms\\s+(\\+?[0-9][0-9\\s()-]{4,})\\s*:\\s*(.+)$",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SMS_WITH_TEXT_COMMAND =
            Pattern.compile("^(.+?)\\s+(?:şu\\s+)?mesaj(?:ını|ini|ı|i)?\\s+(?:gönder|at|yolla|yaz)\\s*:?\\s*(.+)$",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SMS_CONTACT_DRAFT_COMMAND =
            Pattern.compile("^(.+?)\\s+mesaj(?:ı|i)?\\s+(?:gönder|at|yolla|yaz)$",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern LOCATION_TO_CONTACT_COMMAND =
            Pattern.compile("^konumumu (.+) gonder$");
    private static final Pattern CONTACT_LOCATION_COMMAND =
            Pattern.compile("^(.+) konumumu gonder$");

    private DeviceCommandRouter() {
    }

    static Result route(String input) {
        String command = WakeCommandParser.normalize(input);
        if (command.equals("dosya sec") || command.equals("dosyalarimi ac")) {
            return new Result(Action.OPEN_FILE, null, null, null);
        }
        if (command.equals("takvim etkinligi olustur") || command.equals("takvime etkinlik ekle")) {
            return new Result(Action.CREATE_CALENDAR_EVENT, null, null, null);
        }
        if (command.equals("kisiyi ara") || command.equals("birini ara")) {
            return new Result(Action.PICK_PHONE_TO_CALL, null, null, null);
        }
        if (command.equals("sms gonder") || command.equals("mesaj gonder")) {
            return new Result(Action.PICK_PHONE_FOR_SMS, null, null, null);
        }

        Matcher namedSms = SMS_WITH_TEXT_COMMAND.matcher(input.trim());
        if (namedSms.matches()) {
            return new Result(Action.SMS_CONTACT, null,
                    WakeCommandParser.normalize(namedSms.group(1).trim()), namedSms.group(2).trim());
        }

        Matcher namedSmsDraft = SMS_CONTACT_DRAFT_COMMAND.matcher(input.trim());
        if (namedSmsDraft.matches()) {
            return new Result(Action.SMS_CONTACT, null,
                    WakeCommandParser.normalize(namedSmsDraft.group(1).trim()), null);
        }

        Matcher numberSms = SMS_NUMBER_WITH_TEXT_COMMAND.matcher(input.trim());
        if (numberSms.matches()) {
            return new Result(Action.COMPOSE_SMS,
                    numberSms.group(1).replaceAll("[^+0-9]", ""), null, numberSms.group(2).trim());
        }

        String normalizedInput = input.toLowerCase(Locale.ROOT).trim();
        Matcher dial = DIAL_COMMAND.matcher(normalizedInput);
        if (dial.matches()) {
            return new Result(Action.DIAL_NUMBER, dial.group(1).replaceAll("[^+0-9]", ""), null, null);
        }
        Matcher sms = SMS_COMMAND.matcher(input.trim());
        if (sms.matches()) {
            return new Result(Action.COMPOSE_SMS, sms.group(1).replaceAll("[^+0-9]", ""),
                    null, sms.group(2) == null ? null : sms.group(2).trim());
        }
        if (normalizedInput.startsWith("ara ") && normalizedInput.length() > 4) {
            String recipient = normalizedInput.substring(4).trim();
            if (!isPhoneLike(recipient)) {
                return new Result(Action.CALL_CONTACT, null, recipient, null);
            }
        }
        if (normalizedInput.endsWith(" ara") && normalizedInput.length() > 4) {
            String recipient = normalizedInput.substring(0, normalizedInput.length() - 4).trim();
            if (!isPhoneLike(recipient)) {
                return new Result(Action.CALL_CONTACT, null, recipient, null);
            }
        }
        Matcher locationToContact = LOCATION_TO_CONTACT_COMMAND.matcher(command);
        if (locationToContact.matches()) {
            return new Result(Action.SEND_LOCATION_TO_CONTACT, null, locationToContact.group(1), null);
        }
        Matcher contactLocation = CONTACT_LOCATION_COMMAND.matcher(command);
        if (contactLocation.matches()) {
            return new Result(Action.SEND_LOCATION_TO_CONTACT, null, contactLocation.group(1), null);
        }
        if (command.equals("konumumu paylas") || command.equals("konumumu gonder")) {
            return new Result(Action.SHARE_LOCATION, null, null, null);
        }

        String search = afterPrefix(command,
                "webde ara ", "internette ara ", "google da ara ", "arama yap ");
        if (search != null) {
            return new Result(Action.WEB_SEARCH, null, null, search);
        }

        String navigation = afterPrefix(command,
                "yol tarifi ", "navigasyon ", "haritalarda yol tarifi ",
                "haritaya yol tarifi ");
        if (navigation != null) {
            return new Result(Action.OPEN_NAVIGATION, null, null, navigation);
        }
        if (command.equals("haritalari ac") || command.equals("harita ac")) {
            return new Result(Action.OPEN_NAVIGATION, null, null, "");
        }

        String music = afterPrefix(command,
                "muzik ac ", "sarki ac ", "spotify da ac ", "youtube muzikte ac ");
        if (music != null) {
            return new Result(Action.PLAY_MUSIC, null, null, music);
        }
        if (command.equals("muzik ac") || command.equals("muzigi ac")) {
            return new Result(Action.PLAY_MUSIC, null, null, "");
        }

        String app = afterPrefix(command, "uygulama ac ", "uygulamayi ac ", "programi ac ");
        if (app != null) {
            return new Result(Action.OPEN_APP, null, null, app);
        }
        if (command.endsWith(" uygulamasini ac") || command.endsWith(" uygulamasi ac")) {
            String suffix = command.endsWith(" uygulamasini ac")
                    ? " uygulamasini ac" : " uygulamasi ac";
            String appName = command.substring(0, command.length() - suffix.length()).trim();
            if (!appName.isEmpty()) {
                return new Result(Action.OPEN_APP, null, null, appName);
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

    private static boolean isPhoneLike(String value) {
        return value.matches("[+0-9\\s()-]+");
    }
}
