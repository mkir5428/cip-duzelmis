import json
import io
import os
import threading
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch

import voice_server


class GuvenliHesapTest(unittest.TestCase):
    def test_turkce_islem_kelimelerini_hesaplar(self):
        temiz, sonuc = voice_server.guvenli_hesap("12 çarpı 4")
        self.assertEqual(temiz, "12 * 4")
        self.assertEqual(sonuc, 48)

    def test_islem_onceligini_korur(self):
        _, sonuc = voice_server.guvenli_hesap("(5 artı 3) bölü 2")
        self.assertEqual(sonuc, 4)

    def test_buyuk_usleri_reddeder(self):
        with self.assertRaises(ValueError):
            voice_server.guvenli_hesap("2**101")

    def test_uzun_ifadeyi_reddeder(self):
        with self.assertRaises(ValueError):
            voice_server.guvenli_hesap("1" * 201)

    def test_karmasik_ifadeyi_reddeder(self):
        with self.assertRaises(ValueError):
            voice_server.guvenli_hesap("2**(3**100)")


class AsistanYetenekTest(unittest.TestCase):
    @staticmethod
    def text_response(text):
        return SimpleNamespace(
            stop_reason="end_turn",
            content=[SimpleNamespace(type="text", text=text)],
        )

    def test_detayli_cevaba_yeterli_token_ve_guvenli_araclar_sunar(self):
        messages = SimpleNamespace(create=Mock(return_value=self.text_response("Ayrıntılı yanıt.")))
        with patch("voice_server.claude_istemci", return_value=SimpleNamespace(messages=messages)):
            response = voice_server.claude_cevap("Ayrıntılı anlat.")

        self.assertEqual(response, "Ayrıntılı yanıt.")
        call = messages.create.call_args.kwargs
        self.assertEqual(call["max_tokens"], voice_server.ASISTAN_MAX_YANIT_TOKEN)
        self.assertGreater(call["max_tokens"], 350)
        self.assertEqual(
            {tool["name"] for tool in call["tools"]},
            {"guvenli_hesapla", "hava_durumu"},
        )
        self.assertIn("Sabit bir cümle sınırına takılma", call["system"])
        self.assertIn("bir yapay zeka olduğunu dürüstçe söyle", call["system"])

    def test_hesap_araci_sonucunu_sentez_icin_modele_iletir(self):
        messages = SimpleNamespace(create=Mock(side_effect=[
            SimpleNamespace(
                stop_reason="tool_use",
                content=[SimpleNamespace(
                    type="tool_use",
                    id="call-1",
                    name="guvenli_hesapla",
                    input={"ifade": "12 çarpı 4"},
                )],
            ),
            self.text_response("12 çarpı 4, 48 eder."),
        ]))
        with patch("voice_server.claude_istemci", return_value=SimpleNamespace(messages=messages)):
            response = voice_server.claude_cevap("12 çarpı 4 kaç?")

        self.assertEqual(response, "12 çarpı 4, 48 eder.")
        self.assertEqual(messages.create.call_count, 2)
        follow_up = messages.create.call_args.kwargs["messages"]
        self.assertEqual(follow_up[-1]["role"], "user")
        self.assertEqual(follow_up[-1]["content"], [{
            "type": "tool_result",
            "tool_use_id": "call-1",
            "content": "12 * 4 = 48",
        }])

    def test_bagimsiz_arac_cagrilari_eszamanli_calistirilir_ve_sira_korunur(self):
        rendezvous = threading.Barrier(2)
        messages = SimpleNamespace(create=Mock(side_effect=[
            SimpleNamespace(
                stop_reason="tool_use",
                content=[
                    SimpleNamespace(type="tool_use", id="weather-1",
                                    name="hava_durumu", input={"sehir": "Ankara"}),
                    SimpleNamespace(type="tool_use", id="weather-2",
                                    name="hava_durumu", input={"sehir": "İzmir"}),
                ],
            ),
            self.text_response("İki şehir için hava durumu."),
        ]))

        def weather(name, place):
            rendezvous.wait(timeout=2)
            return f"{place} hava bilgisi"

        with (
            patch("voice_server.claude_istemci", return_value=SimpleNamespace(messages=messages)),
            patch("voice_server.hava_cek", side_effect=lambda place: weather("hava", place)),
        ):
            response = voice_server.claude_cevap("Ankara ve İzmir hava durumunu karşılaştır.")

        self.assertEqual(response, "İki şehir için hava durumu.")
        results = messages.create.call_args_list[1].kwargs["messages"][-1]["content"]
        self.assertEqual(
            results,
            [
                {"type": "tool_result", "tool_use_id": "weather-1", "content": "Ankara hava bilgisi"},
                {"type": "tool_result", "tool_use_id": "weather-2", "content": "İzmir hava bilgisi"},
            ],
        )

    def test_hava_araci_sorulan_yeri_kullanir(self):
        messages = SimpleNamespace(create=Mock(side_effect=[
            SimpleNamespace(
                stop_reason="tool_use",
                content=[SimpleNamespace(
                    type="tool_use",
                    id="weather-1",
                    name="hava_durumu",
                    input={"sehir": "Ankara"},
                )],
            ),
            self.text_response("Ankara bugün açık."),
        ]))
        with (
            patch("voice_server.claude_istemci", return_value=SimpleNamespace(messages=messages)),
            patch("voice_server.hava_cek", return_value="Ankara şu an 12 derece.") as weather,
        ):
            response = voice_server.claude_cevap("Ankara'da hava nasıl?")

        self.assertEqual(response, "Ankara bugün açık.")
        weather.assert_called_once_with("Ankara")
        self.assertEqual(
            messages.create.call_args.kwargs["messages"][-1]["content"][0]["content"],
            "Ankara şu an 12 derece.",
        )

    def test_arac_girdileri_sinirlanir_ve_hatada_hassas_detay_donus_yapmaz(self):
        self.assertEqual(
            voice_server._asistan_aracini_calistir(
                "hava_durumu", {"sehir": "x" * 101},
            ),
            "Şehir adı geçersiz.",
        )
        with (
            patch("voice_server.claude_istemci", side_effect=RuntimeError("secret provider detail")),
            patch.object(voice_server.log, "error") as log_error,
        ):
            response = voice_server.isle_komut("Merhaba")[0]

        self.assertEqual(response, "Şu an yanıt oluşturamadım. Biraz sonra tekrar dener misin?")
        log_error.assert_called_once()
        self.assertEqual(
            voice_server._asistan_aracini_calistir(
                "guvenli_hesapla", {"ifade": "1 bölü 0"},
            ),
            "Bu ifadeyi güvenli biçimde hesaplayamadım.",
        )

    def test_bilinmeyen_arac_cagrisi_yurutulmez(self):
        messages = SimpleNamespace(create=Mock(return_value=SimpleNamespace(
            stop_reason="tool_use",
            content=[SimpleNamespace(
                type="tool_use",
                id="unexpected-1",
                name="dosya_sil",
                input={"path": "important.txt"},
            )],
        )))
        with patch("voice_server.claude_istemci", return_value=SimpleNamespace(messages=messages)):
            response = voice_server.claude_cevap("Dosyaya bak.")
        self.assertEqual(response, "İstediğin bilgiyi şu anda tamamlayamadım; tekrar deneyebilir misin?")
        messages.create.assert_called_once()


class KimlikDogrulamaTest(unittest.TestCase):
    def setUp(self):
        self.client = voice_server.app.test_client()

    def test_attachment_route_requires_bearer_auth(self):
        with patch.dict(os.environ, {"ASISTAN_API_KEY": "test-key"}):
            response = self.client.post(
                "/ek/komut",
                data={"attachment": (io.BytesIO(b"test"), "notes.txt",
                                     "text/plain")},
                content_type="multipart/form-data",
            )
        self.assertEqual(response.status_code, 401)

    def test_attachment_route_rejects_mime_spoofing(self):
        with patch.dict(os.environ, {"ASISTAN_API_KEY": "test-key"}):
            response = self.client.post(
                "/ek/komut",
                data={"attachment": (io.BytesIO(b"not-a-png"), "image.png",
                                     "image/png")},
                content_type="multipart/form-data",
                headers={"Authorization": "Bearer test-key"},
            )
        self.assertEqual(response.status_code, 415)

    def test_attachment_route_rejects_oversized_text(self):
        boundary = "attachment-test-boundary"
        payload = b"x" * (2 * 1024 * 1024 + 1)
        body = (
            f"--{boundary}\r\n"
            'Content-Disposition: form-data; name="attachment"; filename="large.txt"\r\n'
            "Content-Type: text/plain\r\n\r\n"
        ).encode("ascii") + payload + f"\r\n--{boundary}--\r\n".encode("ascii")
        with patch.dict(os.environ, {"ASISTAN_API_KEY": "test-key"}):
            response = self.client.post(
                "/ek/komut",
                data=body,
                content_type=f"multipart/form-data; boundary={boundary}",
                headers={"Authorization": "Bearer test-key"},
            )
        self.assertEqual(response.status_code, 413)

    def test_attachment_route_accepts_only_explicit_mime_allowlist(self):
        with patch.dict(os.environ, {"ASISTAN_API_KEY": "test-key"}):
            response = self.client.post(
                "/ek/komut",
                data={"attachment": (io.BytesIO(b"fake"), "notes.exe"),
                      "text": "Bu dosyayı incele"},
                content_type="multipart/form-data",
                headers={"Authorization": "Bearer test-key"},
            )
        self.assertIn(response.status_code, {415, 400})

    def test_attachment_route_passes_bounded_text_to_provider_without_name_or_body_logging(self):
        with (
            patch.dict(os.environ, {"ASISTAN_API_KEY": "test-key"}),
            patch("voice_server.claude_ek_cevap", return_value="Dosya incelendi.") as provider,
        ):
            response = self.client.post(
                "/ek/komut",
                data={"attachment": (io.BytesIO("Merhaba".encode("utf-8")),
                                     "notes.txt",
                                     "text/plain"),
                      "text": "Özetle",
                      "session": "mobile-session",
                      "gecmis": "[]"},
                content_type="multipart/form-data",
                headers={"Authorization": "Bearer test-key"},
            )
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.get_data(as_text=True), "Dosya incelendi.")
        args = provider.call_args.args
        self.assertEqual(args[0], "Özetle")
        self.assertEqual(args[1], "text/plain")
        self.assertEqual(args[2], b"Merhaba")

    def test_saglik_sayfasi_api_anahtarsiz_acik(self):
        with patch.dict(os.environ, {"ASISTAN_API_KEY": ""}):
            response = self.client.get("/")
        self.assertEqual(response.status_code, 200)

    def test_anahtar_yapilandirilmadiysa_api_503_doner(self):
        with patch.dict(os.environ, {"ASISTAN_API_KEY": ""}):
            response = self.client.get("/komut?text=merhaba")
        self.assertEqual(response.status_code, 503)

    def test_anahtar_olmadan_api_401_doner(self):
        with patch.dict(os.environ, {"ASISTAN_API_KEY": "test-key"}):
            response = self.client.get("/komut?text=merhaba")
        self.assertEqual(response.status_code, 401)
        self.assertEqual(response.headers["WWW-Authenticate"], "Bearer")

    def test_gecerli_anahtarla_komut_calisir(self):
        with (
            patch.dict(os.environ, {"ASISTAN_API_KEY": "test-key"}),
            patch("voice_server.isle_komut", return_value=("Tamam.", 200, {})),
        ):
            response = self.client.get(
                "/komut?text=merhaba",
                headers={"Authorization": "Bearer test-key"},
            )
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.get_data(as_text=True), "Tamam.")

    def test_android_gecmis_mesajlarini_sunucu_islecinden_bagimsiz_gonderir(self):
        history = [
            {"role": "user", "content": "Benim adım Deniz"},
            {"role": "assistant", "content": "Memnun oldum."},
        ]
        with (
            patch.dict(os.environ, {"ASISTAN_API_KEY": "test-key"}),
            patch("voice_server.isle_komut", return_value=("Selam Deniz.", 200, {})) as command,
        ):
            response = self.client.post(
                "/komut",
                data={
                    "text": "Adım neydi?",
                    "session": "mobile-session",
                    "gecmis": json.dumps(history, ensure_ascii=False),
                },
                headers={"Authorization": "Bearer test-key"},
            )

        self.assertEqual(response.status_code, 200)
        self.assertEqual(command.call_args.args[1], history)

    def test_komut_hata_yanitinda_saglayici_detaylarini_gizler_ve_loglar(self):
        hata_detayi = "provider API error code=provider-secret-123"
        with (
            patch.dict(os.environ, {"ASISTAN_API_KEY": "test-key"}),
            patch("voice_server.claude_cevap", side_effect=RuntimeError(hata_detayi)),
            patch.object(voice_server.log, "error") as kayitlar,
        ):
            response = self.client.get(
                "/komut?text=merhaba",
                headers={"Authorization": "Bearer test-key"},
            )

        yanit = response.get_data(as_text=True)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.mimetype, "text/plain")
        self.assertEqual(
            yanit,
            "Şu an yanıt oluşturamadım. Biraz sonra tekrar dener misin?",
        )
        self.assertNotIn(hata_detayi, yanit)
        kayitlar.assert_called_once_with("Claude request failed (%s)", "RuntimeError")

    def test_ceviri_form_postunu_destekler(self):
        metin = "Merhaba " * 499 + "Merhaba"
        with (
            patch.dict(os.environ, {"ASISTAN_API_KEY": "test-key"}),
            patch("voice_server.claude_sistem_gorevi", return_value="Hello") as gorev,
        ):
            response = self.client.post(
                "/cevir",
                data={"text": metin, "dil": "ingilizce"},
                headers={"Authorization": "Bearer test-key"},
            )
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.get_data(as_text=True), "Hello")
        self.assertTrue(gorev.call_args.args[1].endswith(metin))

    def test_istek_boyutu_sinirlidir(self):
        self.assertEqual(voice_server.app.config["MAX_CONTENT_LENGTH"], 25_000_000)

    def test_asiri_uzun_metin_komutu_reddeder(self):
        with patch.dict(os.environ, {"ASISTAN_API_KEY": "test-key"}):
            response = self.client.get(
                "/komut",
                query_string={"text": "x" * 20001},
                headers={"Authorization": "Bearer test-key"},
            )
        self.assertEqual(response.status_code, 200)
        self.assertIn("Komut", response.get_data(as_text=True))
        self.assertIn("uzun", response.get_data(as_text=True))

    def test_ses_saglayici_hatasini_detaylariyle_dondurmez(self):
        with (
            patch.dict(os.environ, {"ASISTAN_API_KEY": "test-key"}),
            patch(
                "voice_server.groq_transkript",
                side_effect=RuntimeError("provider-secret-123"),
            ),
            patch.object(voice_server.log, "exception") as log_exception,
        ):
            response = self.client.post(
                "/ses?format=json",
                data={"file": (io.BytesIO(b"x" * 1000), "ses.m4a")},
                content_type="multipart/form-data",
                headers={"Authorization": "Bearer test-key"},
            )

        payload = response.get_json()
        self.assertEqual(payload["transkript"], "")
        self.assertNotIn("provider-secret-123", payload["cevap"])
        log_exception.assert_called_once_with("Groq hatası")


class GroqTest(unittest.TestCase):
    def test_transkripsiyon_bearer_anahtari_gonderir(self):
        yanit = Mock()
        yanit.json.return_value = {"text": "merhaba"}
        with (
            patch.dict(os.environ, {"GROQ_API_KEY": "groq-test"}),
            patch("voice_server.requests.post", return_value=yanit) as post,
        ):
            sonuc = voice_server.groq_transkript(b"ses", "ses.m4a")

        self.assertEqual(sonuc, "merhaba")
        self.assertEqual(
            post.call_args.kwargs["headers"]["Authorization"],
            "Bearer groq-test",
        )


if __name__ == "__main__":
    unittest.main()
