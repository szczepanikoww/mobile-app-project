# Plan testów E2E na wdrożonym środowisku (AWS + Firebase), nagrywanych na aplikacji

Status: propozycja v0.2 · 2026-12-01 · role: **klient** i **trener** (gość tylko jako wejście do rezerwacji)

Cel: ok. 25 scenariuszy end-to-end, które przechodzą przez główne funkcje aplikacji klienta i trenera **na zbudowanej aplikacji Android połączonej z serwerem na AWS (ECS + RDS) i prawdziwym Firebase Auth**, i zostawiają **nagranie wideo każdego przebiegu**. Nie gonimy edge case'ów: każdy scenariusz to ścieżka szczęśliwa plus co najwyżej jedno sprawdzenie stanu widoczne na nagraniu.

Nie zastępujemy istniejących testów (`:server:test`, `desktopTest`). Te sprawdzają logikę lokalnie; E2E pokazują, że całość — aplikacja, Firebase, ALB, ECS, RDS, media — działa razem na wdrożeniu.

---

## 1. Środowisko testowe

| Element | Ustawienie |
|---|---|
| Serwer | Wdrożony `main` na ECS za ALB: `http://<alb-dns-name>` (dziś `trainer-alb-1746874997.eu-central-1.elb.amazonaws.com`). Przed testami: `GET /health` → `200`. |
| Uwierzytelnianie | Task definition z `AUTH_MODE=firebase` i `FIREBASE_PROJECT_ID=<id projektu>` — serwer przyjmuje tylko tokeny Firebase. (Domyślny opis w `aws-setup-guide.md` ma `dev`; testujemy wariant z Firebase.) |
| Płatności | Wariant A (domyślny): bez `PAYMENT_PROVIDER` → fake provider sam potwierdza płatność, rezerwacja przechodzi bez zewnętrznego UI. Wariant B: Stripe test mode (`PAYMENT_PROVIDER=stripe` + klucze w Parameter Store, webhook na `/v1/webhooks/stripe`) — wtedy K3 przechodzi przez PaymentSheet Stripe'a z kartą `4242 4242 4242 4242`. Trzeba ustalić, który wariant jest wdrożony (§9). |
| Aplikacja | Build debug: `./gradlew "-Ptrainer.backend=http://<alb-dns-name>" "-Ptrainer.auth=firebase" :androidApp:installDebug`. `firebase.apiKey` (i `firebase.webClientId` dla Google) w `local.properties`, nie w repo. Cleartext do ALB jest już dozwolony w `network_security_config_debug.xml`. |
| Urządzenie | Emulator Pixel, API 34/35, z Google Play (dla ewentualnego logowania Google), język systemu angielski, animacje wyłączone (`adb shell settings put global window_animation_scale 0`, `transition_animation_scale 0`, `animator_duration_scale 0`), „Pokaż dotknięcia” włączone (`adb shell settings put system show_touches 1`). |
| Wideo testowe | Krótki syntetyczny `technique.mp4` (MP4 — jedyny dozwolony format), wrzucony przed testami: `adb push e2e/assets/technique.mp4 /sdcard/Movies/`. |
| Sieć | Stabilne łącze; testy nie zakładają trybu offline poza K6 (tryb samolotowy przez `adb`). |

### 1.1 Dane: nowe konta na każde uruchomienie

Na wspólnym wdrożeniu nie resetujemy bazy (RDS jest współdzielony z demem zespołu). Zamiast tego **każde uruchomienie zakłada własne konta** z unikalnym znacznikiem:

- `RUN_ID` = data i godzina, np. `20261201-1430`.
- Trener: `e2e-trener-${RUN_ID}@example.com`, klient: `e2e-klient-${RUN_ID}@example.com`, hasło wspólne z sekretu lokalnego (np. zmienna `E2E_PASSWORD`, nie w repo).
- Nazwy syntetyczne („E2E Trener 1430”, „E2E Klient 1430”) — bez prawdziwych danych osobowych, zdrowotnych ani zdjęć ludzi (CLAUDE.md §7).
- Relacja trener–klient powstaje przez **link zaproszenia** (T6 → K0) — czyli tak jak u prawdziwych użytkowników, a przy okazji to testujemy.
- Zaleta: przebiegi się nie gryzą, można je powtarzać, a stany puste (nowe konto bez sesji) są przewidywalne.
- Sprzątanie (opcjonalne, po serii przebiegów): skrypt usuwa konta Firebase `e2e-*` (`accounts:signInWithPassword` → `accounts:delete`). Rekordy w bazie zostają — są syntetyczne.

Alternatywa do szybkich powtórek pojedynczego scenariusza: stała para kont `e2e-trener@…`/`e2e-klient@…` założona raz. Wtedy scenariusze stanu pustego (K1) nie są wiarygodne.

---

## 2. Narzędzie i nagrywanie

**Rekomendacja: [Maestro](https://maestro.mobile.dev)** — scenariusze w YAML, działa z Compose przez warstwę dostępności, nagrywa wideo z poziomu flow, nie wymaga zmian w logice aplikacji. Java 17+, CLI na Windows (lub WSL).

- Każdy flow: `startRecording: <ID>_${RUN_ID}` na początku, `stopRecording` na końcu. Pliki `.mp4` zbiera skrypt do `e2e/recordings/<RUN_ID>/` (katalog w `.gitignore`).
- Wersja „prezentacyjna” jednego przebiegu: `maestro record --local e2e/flows/X1_full_slice.yaml`.
- Awaryjnie: `adb shell screenrecord --bit-rate 6000000 /sdcard/X.mp4` (max 3 min na plik) + `adb pull`.
- Zmienne: `maestro test ... -e RUN_ID=20261201-1430 -e E2E_PASSWORD=...`, w flow `${RUN_ID}`.
- Czas odpowiedzi AWS (zimny start tasku, upload/przetwarzanie wideo) jest dłuższy niż lokalnie: używać `extendedWaitUntil` z timeoutem 15–60 s zamiast stałych pauz.

### 2.1 Zmiany w aplikacji potrzebne do stabilnych selektorów

1. W buildach debug włączyć `Modifier.semantics { testTagsAsResourceId = true }` w korzeniu UI (`MainActivity`), żeby Maestro widział `testTag` jako `id`.
2. Dopisać `testTag` tylko tam, gdzie tekst jest niejednoznaczny lub dynamiczny (zaznaczenie serii w `SetRow`, karty sesji, wiersze próśb). Istniejące tagi: `auth-form`, `auth-submit`, `start`, `requests`, `history`, `payments`, `calendar-list`, `clients-list`, `workout`, `chat-input`, `chat-send`, `client-calendar`, `guest-*`, `trainer-profile`.
3. Resztę selektorów brać z widocznego tekstu. Android wymusza dziś angielski, ale część ekranów trenera (`workout-builder`, `trainer_strings.xml`, `:shared:app`) jest tylko po polsku — selektory będą mieszane.

---

## 3. Scenariusze — konta i wejście

| ID | Scenariusz | Kroki (skrót) | Co ma być widać na nagraniu |
|---|---|---|---|
| **A1** | Rejestracja trenera (Firebase) | Ekran powitalny → „Log in” → „Create account” → imię, e-mail `e2e-trener-…`, hasło, „I’m a trainer”, zgoda na regulamin → utwórz | Shell trenera (Start, Kalendarz, Podopieczni, Plany); pusty Start („No sessions planned”, „No requests”) |
| **A2** | Błędne hasło i ponowne logowanie | Wyloguj → logowanie ze złym hasłem → komunikat → poprawne hasło | „Wrong email or password.” (ten sam dla nieznanego e-maila); po poprawnym — Start trenera |
| **A3** | Sesja przetrwa restart | Zalogowany trener → `stopApp` → `launchApp` (bez czyszczenia) | Od razu shell trenera, bez ekranu logowania (token Firebase odświeżony) |
| **A4** | (opcjonalnie, ręcznie nagrany) Logowanie Google | „Continue with Google” → konto testowe Google na emulatorze | Uzupełnienie konta (imię, rola, zgoda) albo od razu shell. Maestro nie obsłuży dobrze systemowego okna Google — nagrać `adb screenrecord` ręcznie. |

## 4. Scenariusze — trener

| ID | Scenariusz | Kroki (skrót) | Co ma być widać na nagraniu |
|---|---|---|---|
| **T0** | Konfiguracja profilu | Górny pasek → profil → dane, cena sesji, siłownia, godziny pracy → zapisz | Dane zapisane po ponownym otwarciu (to warunek, żeby klient mógł prosić o termin) |
| **T1** | Start trenera | Start (`start`) | Karta „Next session”, „Needs your reply” z licznikiem, „Payments this week”, „Session history” |
| **T2** | Akceptacja prośby o sesję | Start → „Needs your reply” (`requests`) → prośba z K3 → „Accept request” | Prośba znika, sesja potwierdzona w kalendarzu, licznik spada |
| **T3** | Odpowiedź na zmianę terminu | `requests` → prośba z K9 → akceptuj (albo „Send proposal” z innym terminem) | Sesja przeniesiona dopiero po akceptacji |
| **T4** | Kalendarz i blokada czasu | Kalendarz → dzień/tydzień → plus → „Block time” → zapisz | Blok „Unavailable” w agendzie; wolne okna między sesjami |
| **T5** | Nowa sesja z podopiecznym | Plus → „Book a session with a trainee” → klient, termin → zapisz | Sesja w kalendarzu; termin na bloku z T4 odrzucony przez serwer |
| **T6** | Zaproszenie podopiecznego | Plus lub Podopieczni → „Invite trainee” → link | Arkusz udostępniania z linkiem `trainingapp://join/<kod>`; skrypt odczytuje kod (§7) dla K0 |
| **T7** | Karta podopiecznego | Podopieczni (`clients-list`) → klient → dane, notatka (dodaj), plan, historia, rekordy, pomiary | Notatka zapisana; sekcje bez zgody klienta pokazują „nie udostępniono”, nie błąd |
| **T8** | Plan: utworzenie i przypisanie | Plany → „Nowy plan” → nazwa, dzień, 2 ćwiczenia z biblioteki, serie → „Zapisz plan” → „Przypisz podopiecznemu” → klient → „Przypisz plan” | „Plan „…” przypisany: …” |
| **T9** | Plan vs wynik | Podopieczni → klient → historia treningów → trening z K5 | Porównanie seria po serii |
| **T10** | Wideo techniki: przegląd i odpowiedź | Start → „Needs your reply” → wideo z K7 → odtwórz → odpowiedz | Miniatura i odtwarzanie z serwera (S3/media); po odpowiedzi wideo znika z „Needs your reply” |
| **T11** | Obecność | Start → „Session history” → sesja → „Took place” / „No-show” → korekta | ✓/✗, licznik „To mark” spada, korekta zmienia stan |

## 5. Scenariusze — klient

| ID | Scenariusz | Kroki (skrót) | Co ma być widać na nagraniu |
|---|---|---|---|
| **K0** | Rejestracja klienta z linku zaproszenia | `adb shell am start -a android.intent.action.VIEW -d trainingapp://join/<kod> pl.trainerapp` → „Create account” → „I want to train” → utwórz | Po rejestracji klient jest połączony z trenerem z A1 (trener widoczny na Start / w profilu) |
| **K1** | Start klienta | Home | Zakładki Home / Calendar / Progress / Wallet; „You have no sessions planned.”; brak planu na dziś (przed T8) |
| **K2** | Gość przegląda trenera | Wylogowany: lista trenerów (`guest-trainers`) → profil `E2E Trener …` (`trainer-profile`) → „Log in to ask for a session” → logowanie | Publiczny profil z danymi z T0; po zalogowaniu otwiera się arkusz prośby z wybranym trenerem (sam się nie wysyła) |
| **K3** | Prośba o sesję z płatnością | Calendar → „Request a session” → termin z godzin pracy z T0 → płatność → wyślij | Status „czeka na trenera”; płatność w Wallet (wariant A: od razu potwierdzona; wariant B: przez Stripe, „pending” do webhooka); brak opcji gotówki |
| **K4** | Wycofanie prośby | Druga prośba → szczegóły → „Withdraw request” | Zmiana statusu po odpowiedzi serwera; zwrot w Wallet |
| **K5** | Trening na żywo z planu | Home → „Start workout” → 2–3 serie (kg/powt.) → zaznacz → „Add set” → „Finish” → „Finish workout” | Wartości z planu z T8 („Plan: …”); pasek przerwy (−15 s / +15 s / „Skip rest”); podsumowanie „x/y sets · … of the plan”; synchronizacja z serwerem |
| **K6** | Trening przeżywa zabicie aplikacji i brak sieci | W trakcie K5: tryb samolotowy → zaznacz serię → `killApp` → uruchom → wyłącz tryb samolotowy | Serie na miejscu; status synchronizacji: oczekuje → wysłane; brak duplikatów serii u trenera (T9) |
| **K7** | Nagranie techniki do serii | W treningu: akcja wideo przy serii → `technique.mp4` z galerii → wyślij | Wysyłanie → przetwarzanie → gotowe; wiadomość z wideo w czacie; nie da się odtworzyć przed „gotowe” |
| **K8** | Postępy i historia | Progress → trening z K5 | Trening w historii, rekordy; podsumowanie tylko do odczytu |
| **K9** | Zmiana terminu | Potwierdzona sesja (po T2) → „Change time” → nowy termin | „Change waiting for trainer”; **oryginalny termin nadal potwierdzony** |
| **K10** | Odwołanie z wyceną | Potwierdzona sesja → „Cancel session” → arkusz z wyceną z serwera → potwierdź | Kwota i waluta z wyceny albo „bez opłaty”; przycisk nazywa kwotę; „Cancelled” po potwierdzeniu serwera |
| **K11** | Czat z trenerem | Ikona czatu → wątek → `chat-input` → `chat-send` | Wiadomość dostarczona; odpowiedź trenera z T10 widoczna (WebSocket przez ALB) |
| **K12** | Portfel i wylogowanie | Wallet → płatności → menu awatara → „Log out” | Płatności z K3/K4 z poprawnymi statusami; ekran logowania |

## 6. Kolejność i scenariusz przekrojowy

Na jednym emulatorze role przełączamy wylogowaniem (`common/logout.yaml`). Kolejność jednego pełnego przebiegu:

1. **Trener:** A1 → A2 → A3 → T0 → T4 → T6 (kod zaproszenia)
2. **Klient:** K0 → K1 → K2 → K3 → K4 → logout
3. **Trener:** T1 → T2 → T5 → T7 → T8 → logout
4. **Klient:** K5 → K6 → K7 → K8 → K9 → logout
5. **Trener:** T9 → T10 → T11 → T3 → logout
6. **Klient:** K10 → K11 → K12

**X1 — główne nagranie (5–7 min, jeden plik):** rejestracja trenera i profil → zaproszenie → rejestracja klienta z linku → prośba o sesję z płatnością → trener akceptuje i przypisuje plan → klient robi trening i wysyła wideo techniki → trener odpowiada, porównuje plan z wynikiem i zaznacza obecność → klient widzi odpowiedź. Składany z flows przez `runFlow`, z jednym `startRecording` na całość. Przy dwóch emulatorach (`--device`) można nagrać obie strony obok siebie.

---

## 7. Struktura w repozytorium

```
e2e/
  README.md                  # wymagania, zmienne, jak uruchomić, gdzie są nagrania
  config.yaml                # executionOrder zgodny z §6
  flows/
    common/                  # register_trainer, register_client, login_*, logout, open_invite
    accounts/A1..A3.yaml
    trainer/T0..T11.yaml
    client/K0..K12.yaml
    X1_full_slice.yaml
  assets/technique.mp4       # syntetyczne wideo testowe
  scripts/
    run-e2e.ps1              # health check, install, RUN_ID, push wideo, maestro test, zebranie nagrań
    cleanup-firebase.ps1     # usunięcie kont e2e-* z Firebase
recordings/                  # ignorowane przez git
```

`run-e2e.ps1` w skrócie:

1. `Invoke-WebRequest http://<alb>/health` — przerwij, jeśli nie `200` (np. ECS wstrzymany na przerwę).
2. Build i `installDebug` z `trainer.backend=http://<alb>`, `trainer.auth=firebase`; `adb shell pm clear pl.trainerapp`.
3. Ustawienia emulatora (animacje, `show_touches`), `adb push` wideo.
4. `maestro test e2e/flows --config e2e/config.yaml -e RUN_ID=$runId -e E2E_PASSWORD=$env:E2E_PASSWORD --format junit --output e2e/recordings/$runId/report.xml`.
5. Kod zaproszenia z T6: flow kopiuje link (`copyTextFrom`) i otwiera go przez `openLink: trainingapp://join/...` w K0 (Maestro przechowuje skopiowany tekst w `${maestro.copiedText}`).
6. Przeniesienie `.mp4` do `e2e/recordings/<RUN_ID>/`.

### 7.1 Przykładowe flows

`e2e/flows/common/register_trainer.yaml`:

```yaml
appId: pl.trainerapp
---
- launchApp:
    clearState: true
- tapOn: "Log in"
- tapOn: "Create account"
- tapOn: "Full name"
- inputText: "E2E Trener ${RUN_ID}"
- tapOn: "Email address"
- inputText: "e2e-trener-${RUN_ID}@example.com"
- tapOn: "Password"
- inputText: ${E2E_PASSWORD}
- tapOn: "I’m a trainer"
- tapOn: "Terms and privacy policy"   # zgoda — selektor do potwierdzenia w maestro studio
- tapOn:
    id: "auth-submit"
- extendedWaitUntil:                  # Firebase signUp + POST /v1/accounts na AWS
    visible: "Plany"
    timeout: 30000
```

`e2e/flows/client/K0_register_from_invite.yaml`:

```yaml
appId: pl.trainerapp
---
- startRecording: "K0_register_from_invite_${RUN_ID}"
- launchApp:
    clearState: true
- openLink: ${maestro.copiedText}     # trainingapp://join/<kod> skopiowany w T6
- tapOn: "Log in"
- tapOn: "Create account"
- tapOn: "Full name"
- inputText: "E2E Klient ${RUN_ID}"
- tapOn: "Email address"
- inputText: "e2e-klient-${RUN_ID}@example.com"
- tapOn: "Password"
- inputText: ${E2E_PASSWORD}
- tapOn: "I want to train"
- tapOn: "Terms and privacy policy"
- tapOn:
    id: "auth-submit"
- extendedWaitUntil:
    visible: "E2E Trener ${RUN_ID}"   # klient połączony z trenerem
    timeout: 30000
- stopRecording
```

`e2e/flows/client/K5_live_workout.yaml`:

```yaml
appId: pl.trainerapp
---
- startRecording: "K5_live_workout_${RUN_ID}"
- tapOn: "Start workout"
- assertVisible:
    text: "Plan: .*"
- tapOn:
    id: "set-done-0"                  # tag do dodania w SetRow (§2.1)
- assertVisible: "Skip rest"
- tapOn: "+15 s"
- tapOn: "Skip rest"
- tapOn: "Add set"
- tapOn: "Finish"
- tapOn: "Finish workout"
- extendedWaitUntil:
    visible:
      text: ".*sets · .* of the plan"
    timeout: 20000
- stopRecording
```

Selektory pochodzą z bieżących `strings.xml`; przy pierwszym przebiegu trzeba je potwierdzić w `maestro studio` na aplikacji połączonej z AWS.

---

## 8. Plan wdrożenia

| Krok | Zakres | Wynik |
|---|---|---|
| 1 | Potwierdzić konfigurację AWS (`AUTH_MODE=firebase`, `FIREBASE_PROJECT_ID`, wariant płatności), build z `trainer.auth=firebase` | `/health` = 200, ręczne logowanie z emulatora działa |
| 2 | Maestro, `testTagsAsResourceId` w debug, `common/` (rejestracja, logowanie, wylogowanie) | Nagrane A1–A3 |
| 3 | T0, T6, K0 (konto + zaproszenie + relacja) | Para kont połączona automatycznie |
| 4 | Brakujące `testTag` (serie, karty sesji, prośby) | Stabilne selektory dla K5, T2 |
| 5 | Pozostałe scenariusze klienta i trenera w kolejności §6 | Komplet nagrań |
| 6 | X1 + `run-e2e.ps1` + `cleanup-firebase.ps1` | Jedno polecenie → raport JUnit + folder nagrań |

## 9. Poza zakresem i otwarte pytania

Poza zakresem: iOS, desktop, testy obciążeniowe AWS, konflikty synchronizacji poza K6, wygaśnięcie wyceny odwołania, duże czcionki i długie teksty (to lepiej pokrywają testy jednostkowe i ręczny przegląd UI).

Do ustalenia w zespole:

1. **Płatności na AWS:** fake provider czy Stripe test mode? Przy Stripe K3 przechodzi przez zewnętrzny PaymentSheet, a webhook po HTTP może nie zadziałać (Stripe może wymagać HTTPS) — wtedy płatność zostanie „pending”.
2. **Seed demo na AWS:** przy `TRAINER_PROFILE=local` w bazie są konta demo. Testy ich nie używają, ale publiczna lista trenerów w K2 pokaże też trenerów demo — flow musi wyszukać `E2E Trener ${RUN_ID}`, nie pierwszego z listy.
3. **Rodzaj nagrań:** surowe (`startRecording`, do raportu) czy prezentacyjne (`maestro record`, do obrony projektu)?
4. **Jeden czy dwa emulatory** w X1?
5. **Zgoda na `testTag`** w komponentach wspólnych (`SetRow`, karty sesji) — to zmiana w kodzie współdzielonym (CLAUDE.md §9.4).
