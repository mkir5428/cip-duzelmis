package com.asistan.cip;

final class DeviceActionErrorMapper {
    private DeviceActionErrorMapper() {
    }

    static String message(DeviceCommandRouter.Action action, Exception error) {
        if (action == DeviceCommandRouter.Action.PICK_PHONE_TO_CALL
                || action == DeviceCommandRouter.Action.PICK_PHONE_FOR_SMS) {
            if (error instanceof SecurityException) {
                return "Android seçilen kişinin telefon bilgisini uygulamayla paylaşmadı. Kişiyi yeniden seç.";
            }
            return "Kişi seçici açılamadı. Cihazındaki kişiler uygulamasının kullanılabilir olduğunu kontrol et.";
        }
        if (action == DeviceCommandRouter.Action.CREATE_CALENDAR_EVENT) {
            return "Takvim etkinliği açılamadı. Cihazındaki takvim uygulamasının kullanılabilir olduğunu kontrol et.";
        }
        if (action == DeviceCommandRouter.Action.OPEN_FILE) {
            return "Dosya seçici açılamadı. Android dosya seçicisinin kullanılabilir olduğunu kontrol et.";
        }
        if (action == DeviceCommandRouter.Action.DIAL_NUMBER) {
            return "Arama başlatılamadı. Telefon iznini ve cihazının arama desteğini kontrol et.";
        }
        if (action == DeviceCommandRouter.Action.COMPOSE_SMS) {
            return "SMS gönderilemedi veya mesaj ekranı açılamadı. SMS iznini ve cihaz desteğini kontrol et.";
        }
        if (action == DeviceCommandRouter.Action.SHARE_LOCATION
                || action == DeviceCommandRouter.Action.SEND_LOCATION_TO_CONTACT) {
            return "Konum alınamadı veya paylaşım başlatılamadı; konum gönderilmedi.";
        }
        if (action == DeviceCommandRouter.Action.CALL_CONTACT
                || action == DeviceCommandRouter.Action.SMS_CONTACT) {
            return "Kişi bulunamadı veya kişi işlemi başlatılamadı.";
        }
        if (action == DeviceCommandRouter.Action.OPEN_APP) {
            return "Uygulama açılamadı veya cihazda yüklü değil.";
        }
        if (action == DeviceCommandRouter.Action.WEB_SEARCH) {
            return "Tarayıcıda arama açılamadı. Cihazındaki tarayıcıyı kontrol et.";
        }
        if (action == DeviceCommandRouter.Action.OPEN_NAVIGATION) {
            return "Harita veya navigasyon uygulaması açılamadı.";
        }
        if (action == DeviceCommandRouter.Action.PLAY_MUSIC) {
            return "Müzik uygulaması açılamadı veya desteklenen uygulama yüklü değil.";
        }
        return "İstenen cihaz işlemi açılamadı.";
    }
}
