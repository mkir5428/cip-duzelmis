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
        NAVIGATE,
        OPEN_MUSIC,
        OPEN_APP
    }

    static final class Result {
        final Action action;
        final String phoneNumber;
        final String destination;
        final String appName;

        private Result(Action action, String phoneNumber) {
            this.action = action;
            this.phoneNumber = phoneNumber;
            this.destination = null;
            this.appName = null;
        }

        private Result(Action action, String phoneNumber, String destination, String appName) {
            this.action = action;
            this.phoneNumber = phoneNumber;
            this.destination = destination;
            this.appName = appName;
        }
    }

    private static final Pattern DIAL_COMMAND =
            Pattern.compile("^(?:ara|numarayi ara|numarayı ara)\\s+(\\+?[0-9][0-9\\s()-]{4,})$");
    private static final Pattern SMS_COMMAND =
            Pattern.compile("^sms\\s+(\\+?[0-9][0-9\\s()-]{4,})$");
    private static final Pattern NAVIGATE_COMMAND =
            Pattern.compile("^(?:yol tarifi|navigasyon|rota)\\s*[:;-]?\\s*(.+)$");

    private DeviceCommandRouter() {
    }

    static Result route(String input) {
        String command = WakeCommandParser.normalize(input);
        String normalizedInput = command;
        if (command.equals("dosya sec") || command.equals("dosyalarimi ac")) {
            return new Result(Action.OPEN_FILE, null);
        }
        if (command.equals("takvim etkinligi olustur") || command.equals("takvime etkinlik ekle")) {
            return new Result(Action.CREATE_CALENDAR_EVENT, null);
        }
        if (command.equals("kisiyi ara") || command.equals("birini ara")) {
            return new Result(Action.PICK_PHONE_TO_CALL, null);
        }
        if (command.equals("sms gonder") || command.equals("mesaj gonder")) {
            return new Result(Action.PICK_PHONE_FOR_SMS, null);
        }
        if (command.equals("muzik ac") || command.equals("müzik aç")
                || command.equals("muzik oynatici ac") || command.equals("müzik çalar aç")) {
            return new Result(Action.OPEN_MUSIC, null);
        }

        Matcher navigate = NAVIGATE_COMMAND.matcher(normalizedInput);
        if (navigate.matches()) {
            String destination = navigate.group(1).trim();
            if (!destination.isEmpty()) {
                return new Result(Action.NAVIGATE, null, destination, null);
            }
        }
        String appCommand = normalizedInput.trim();
        if (appCommand.endsWith(" uygulamasını aç")) {
            appCommand = appCommand.substring(0, appCommand.length() - " uygulamasını aç".length()).trim();
        } else if (appCommand.endsWith(" uygulamasini aç")) {
            appCommand = appCommand.substring(0, appCommand.length() - " uygulamasini aç".length()).trim();
        } else if (appCommand.endsWith(" aç")) {
            appCommand = appCommand.substring(0, appCommand.length() - 2).trim();
        } else if (appCommand.endsWith(" ac")) {
            appCommand = appCommand.substring(0, appCommand.length() - 3).trim();
        } else {
            appCommand = "";
        }
        if (appCommand.equals("haritalar") || appCommand.equals("harita")
                || appCommand.equals("spotify") || appCommand.equals("youtube music")
                || appCommand.equals("telefon") || appCommand.equals("mesaj")
                || appCommand.equals("takvim") || appCommand.equals("dosya")
                || appCommand.equals("kamera")) {
            return new Result(Action.OPEN_APP, null, null, appCommand);
        }

        String rawNormalizedInput = input.toLowerCase(Locale.ROOT);
        Matcher dial = DIAL_COMMAND.matcher(rawNormalizedInput);
        if (dial.matches()) {
            return new Result(Action.DIAL_NUMBER, dial.group(1).replaceAll("[^+0-9]", ""));
        }
        Matcher sms = SMS_COMMAND.matcher(rawNormalizedInput);
        if (sms.matches()) {
            return new Result(Action.COMPOSE_SMS, sms.group(1).replaceAll("[^+0-9]", ""));
        }
        return null;
    }
}
