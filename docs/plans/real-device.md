# Plan: aplikacja na prawdziwym telefonie (AWS + Firebase, pełna funkcjonalność)

Status: propozycja v0.1 · 2026-12-02 · gałąź `convert_app_to_real_phone`

**Cel:** zainstalować aplikację Android na fizycznym telefonie (nie emulatorze) tak, żeby działało wszystko, co działa dziś na emulatorze: logowanie Firebase (e-mail + Google), połączenie z serwerem na AWS (ECS + RDS), trener i klient end-to-end, czat, wideo techniki (nagrywanie, upload, odtwarzanie), płatności przy rezerwacji, timer przerwy z powiadomieniem, logowanie treningu offline, link zaproszenia.

**Poza zakresem:** publikacja w Google Play, iOS, powiadomienia push FCM (serwer ma tylko zaślepkę — patrz §9), integracje zdrowotne.

Powiązane: [e2e-tests.md](e2e-tests.md) (testy na tym samym środowisku), [firebase-auth.md](firebase-auth.md), [../aws-setup-guide.md](../aws-setup-guide.md), [../infrastructure-aws.md](../infrastructure-aws.md), [../features/stripe-payments.md](../features/stripe-payments.md).

---

## 1. Stan obecny (sprawdzony w kodzie 2026-12-02)

| Obszar | Gdzie | Stan | Problem na telefonie |
|---|---|---|---|
| Adres serwera | `androidApp/build.gradle.kts` → `BuildConfig.TRAINER_BACKEND`, `TrainingApplication` (`localHost = "10.0.2.2"`) | `-Ptrainer.backend=local` wskazuje `10.0.2.2` (alias komputera **tylko w emulatorze**); `-Ptrainer.backend=http://…` przyjmuje dowolny URL. | `local` nie działa na telefonie. Trzeba podać adres ALB (albo IP komputera w LAN). |
| HTTP vs HTTPS | `res/xml/network_security_config_debug.xml`, `network_security_config.xml` | Debug: cleartext dozwolony do `10.0.2.2`, `localhost` i ALB `trainer-alb-1746874997…elb.amazonaws.com`. Release: tylko HTTPS. | Build **release** nie połączy się z ALB po HTTP. Na teraz instalujemy build debug albo dodajemy HTTPS (§3). |
| Auth w aplikacji | `local.properties`: `trainer.auth=firebase`, `firebase.apiKey`, `firebase.webClientId` | Firebase REST + Credential Manager (Google). | Google sign-in na telefonie wymaga, by **SHA-1 klucza podpisu** APK był dodany w Firebase (§4.2). |
| Auth na serwerze AWS | `server/aws/task-api.json` | `TRAINER_PROFILE=local`, **`AUTH_MODE=dev`**, brak `FIREBASE_PROJECT_ID`. | Serwer odrzuci tokeny Firebase (`401`). Trzeba przełączyć na `firebase` (§2.1). |
| Media (wideo techniki, galeria) | `ServerConfig.media.storageDir` = `MEDIA_STORAGE_DIR` (domyślnie `build/media-storage`) | Pliki zapisywane na **dysku kontenera Fargate**. Serwer nie ma klienta S3 (bucket z kroku 4 przewodnika nie jest używany). | Każdy redeploy / restart tasku **kasuje wszystkie filmy i zdjęcia**. Do demo na telefonie trzeba to naprawić (§2.3). |
| Linki do mediów | `PUBLIC_BASE_URL` w task definition, `rebaseUrl(...)` w aplikacji | Aplikacja podmienia host w `playbackUrl` na swój `baseUrl`. | OK, jeśli `PUBLIC_BASE_URL` = adres ALB. Sprawdzić na telefonie. |
| Płatności | `PAYMENT_PROVIDER` (brak → fake), `StripePaymentSheetHost.kt` | Fake provider sam potwierdza płatność po ~3 s. | Działa bez zmian. Stripe test mode — opcjonalnie (§2.4). |
| Link zaproszenia | `InviteBaseUrl = "trainingapp://join/"` (`pl/trainer/domain/Models.kt`), intent-filter w `AndroidManifest.xml` | Własny schemat. | Messenger/WhatsApp/SMS często **nie robią z `trainingapp://` klikalnego linku**. Ręczne wpisanie kodu działa zawsze (§5.3). |
| Push | `server/.../platform/Worker.kt` | Tylko log „push would be sent”. Brak FCM w aplikacji. | Nie blokuje — aplikacja odświeża dane przez polling/WebSocket. |
| Powiadomienie timera | `POST_NOTIFICATIONS`, `SCHEDULE_EXACT_ALARM` w manifeście | Działa na emulatorze. | Na telefonach z agresywnym oszczędzaniem baterii (Xiaomi, Samsung, Huawei) alarm może się spóźniać (§5.4). |
| Wersja / podpis | `versionCode = 1`, brak `signingConfigs` | Debug podpisany kluczem debug z komputera, który budował. | APK od różnych osób mają różne podpisy → reinstalacja kasuje dane, a Google sign-in wymaga SHA-1 każdego klucza (§4). |

---

## 2. Backend na AWS (zrobić najpierw)

### 2.1 Przełączyć serwer na Firebase

1. W `server/aws/task-api.json` (i w konsoli ECS — nowa rewizja task definition):
   - `AUTH_MODE` = `firebase`
   - dodać `FIREBASE_PROJECT_ID` = `trainer-app-5a5cd` (id projektu, nie jest sekretem)
   - `TRAINER_PROFILE` zostaje `local` na czas demo (Flyway przy starcie, seed demo). Uwaga: w `local` + `firebase` konta demo z seeda nie mają powiązanego konta Firebase.
2. Powiązać demo-trenerów z kontami Firebase: `tools/firebase-link-trainers.ps1` (patrz `firebase-auth.md` §7) — albo założyć nowe konta przez rejestrację w aplikacji.
3. Force new deployment, potem `GET http://<alb>/health` → `200`.
4. Sprawdzić w CloudWatch (`/ecs/trainer-api`), że po zalogowaniu z telefonu nie ma `401` na `/v1/me` i `/api/v1/trainer/dashboard`.

**Decyzja (R1): tylko Firebase** na serwerze AWS. Logowanie `dev.<subject>` zostaje wyłącznie lokalnie i w testach.

### 2.2 HTTPS (zalecane, nie blokujące)

| Wariant | Co trzeba | Konsekwencje |
|---|---|---|
| **A. Bez domeny (szybko)** | Nic — ALB po HTTP, wyjątek w `network_security_config_debug.xml` już jest. | Instalujemy tylko build **debug**. Tokeny Firebase idą po HTTP (akceptowalne dla demo uczelnianego, nie dla prawdziwych użytkowników). Stripe webhook może wymagać HTTPS. |
| **B. Domena + ACM** (~40–60 zł/rok) | Domena → rekord CNAME/ALIAS na ALB → certyfikat ACM → listener 443 na ALB, port 443 w `trainer-alb-sg`, przekierowanie 80→443. `PUBLIC_BASE_URL=https://api.<domena>`. | Działa build release, nie trzeba wyjątku cleartext, Stripe webhook bez problemu. |

| **C. CloudFront przed ALB (wybrane, R3)** | CloudFront → Create distribution: origin = DNS ALB, protokół do originu **HTTP only** (port 80); viewer protocol **Redirect HTTP to HTTPS**; allowed methods **GET, HEAD, OPTIONS, PUT, POST, PATCH, DELETE**; cache policy **CachingDisabled**; origin request policy **AllViewerExceptHostHeader** (przekazuje `Authorization`, query i body); origin response timeout max (60 s). WebSocket działa bez dodatkowej konfiguracji. Task definition: `PUBLIC_BASE_URL=https://<id>.cloudfront.net`. | Darmowy adres `https://<id>.cloudfront.net` z certyfikatem AWS, bez kupowania domeny. Działa build release, cleartext niepotrzebny. Do sprawdzenia: długi upload wideo (limit czasu originu) i reconnect WebSocketu. Docelowo ALB może przyjmować ruch tylko z CloudFront (managed prefix list w `trainer-alb-sg`). |

Uwaga: dla samego adresu ALB (`*.elb.amazonaws.com`) nie da się wystawić certyfikatu ACM — dlatego CloudFront albo własna domena.

Decyzja (R3): **C**. Wariant A zostaje jako zapasowy (wyjątek cleartext w debug nie przeszkadza).

Jeśli adres ALB się zmieni (odtworzenie load balancera), trzeba zaktualizować `network_security_config_debug.xml` i przebudować APK.

### 2.3 Trwałe media (blokujące dla wideo techniki)

Dziś pliki lądują w efemerycznym systemie plików kontenera. Opcje:

| Opcja | Praca | Uwagi |
|---|---|---|
| **S3 (docelowo)** | Zaimplementować `MediaStorage` na AWS SDK (`PutObject`/`GetObject` albo presigned URL), wybierane zmienną `MEDIA_STORAGE=s3` + `MEDIA_BUCKET`. Rola `trainerTaskRole` ma już uprawnienia do bucketa (krok 8 przewodnika). | Zgodne z architekturą; bucket i lifecycle już istnieją. Test integracyjny z LocalStack/MinIO albo za flagą. |
| **EFS (szybko)** | Wolumen EFS zamontowany w task definition pod `MEDIA_STORAGE_DIR`. | Bez zmian w kodzie, ale dodatkowa usługa (koszt, security group NFS 2049). |
| **Nic (ryzyko)** | — | Filmy znikają po każdym deployu. Dopuszczalne tylko, jeśli nie wdrażamy w trakcie demo. |

**Decyzja (R4): S3**, jako osobne zadanie w tej gałęzi (P4).

### 2.4 Płatności

- Domyślnie fake provider (brak `PAYMENT_PROVIDER`) — rezerwacja przechodzi sama po ~3 s. Wystarczy do demo.
- Opcjonalnie Stripe test mode: `PAYMENT_PROVIDER=stripe`, `STRIPE_SECRET_KEY`, `STRIPE_PUBLISHABLE_KEY`, `STRIPE_WEBHOOK_SECRET` w Parameter Store → `secrets` w task definition; webhook w panelu Stripe na `<server>/v1/webhooks/stripe` (prawdopodobnie wymaga HTTPS → wariant 2.2 B). Karta testowa `4242 4242 4242 4242`; BLIK/Przelewy24 w trybie testowym.

**Decyzja (R2): fake provider (mock Stripe).** Nic nie zmieniamy — `PAYMENT_PROVIDER` nie ustawiony. Aplikacja na telefonie nie otwiera PaymentSheet; rezerwacja przechodzi do „opłacone” po potwierdzeniu z serwera.

---

## 3. Build aplikacji pod telefon

### 3.1 Konfiguracja (bez commitowania sekretów)

W `local.properties` (nie w repo) na komputerze, który buduje:

```properties
trainer.auth=firebase
firebase.apiKey=<Web API key>
firebase.webClientId=<OAuth web client id>
```

Adres serwera jako parametr Gradle (nie commitować do `gradle.properties`):

```powershell
./gradlew "-Ptrainer.backend=http://trainer-alb-1746874997.eu-central-1.elb.amazonaws.com" :androidApp:assembleDebug
```

### 3.2 Zmiany w kodzie / buildzie

1. **`trainer.backend` w `local.properties`** — dziś czytany tylko z `providers.gradleProperty`. Zmienić na `setting("trainer.backend", "demo")`, żeby działał też z `local.properties` jak reszta ustawień (mniej pomyłek przy budowaniu z Android Studio).
2. **Backend `lan`** (opcjonalnie, do pracy z lokalnym serwerem na telefonie): `BackendConfig.parse` przyjmuje już pełny URL, więc `-Ptrainer.backend=http://192.168.x.x:8080` wystarczy — ale ten adres trzeba dodać do `network_security_config_debug.xml`. Alternatywa bez zmian w konfiguracji: `adb reverse tcp:8080 tcp:8080` + `-Ptrainer.backend=http://localhost:8080` (localhost już jest na liście wyjątków).
3. **Wspólny klucz podpisu dla zespołu** (§4.1): `signingConfigs` czytający keystore i hasła z `local.properties` (`signing.storeFile`, `signing.storePassword`, `signing.keyAlias`, `signing.keyPassword`), użyty w buildzie debug/showcase. Bez pliku → domyślny klucz debug (nic się nie psuje u osób bez keystore'a).
4. **Opcjonalny build type `showcase`** (`initWith(debug)`, `isDebuggable=false`, minifikacja wyłączona, ten sam network config co debug) — APK do pokazania, bez narzędzi debugowych. Albo po prostu debug.
5. **`versionCode`/`versionName`** — podbijać przy każdej dystrybucji (np. z `git rev-list --count HEAD`), żeby aktualizacja przez App Distribution / `adb install -r` działała.
6. **Ekran „O aplikacji” / log startowy** z adresem backendu i trybem auth (tylko debug) — szybka diagnoza „dlaczego nie działa na telefonie X”. Opcjonalne.

---

## 4. Firebase

### 4.1 Podpis i SHA-1

Google sign-in przez Credential Manager działa tylko, gdy SHA-1 (i SHA-256) certyfikatu, którym podpisano APK, jest dodany w **Firebase Console → Ustawienia projektu → Twoje aplikacje → Android `pl.trainerapp`**.

- Na emulatorze działało, bo ktoś dodał SHA-1 swojego `~/.android/debug.keystore`. Na telefonie z APK zbudowanym przez **inną osobę** Google sign-in zwróci błąd.
- Rozwiązanie: jeden wspólny keystore zespołu (§3.2 pkt 3), przechowywany poza repo (np. wspólny dysk / menedżer haseł), jego SHA-1 i SHA-256 w Firebase.
- Odczyt: `keytool -list -v -keystore <plik> -alias <alias>` albo `./gradlew :androidApp:signingReport`.

### 4.2 Ustawienia projektu Firebase

- [ ] Aplikacja Android `pl.trainerapp` zarejestrowana w projekcie `trainer-app-5a5cd`, SHA-1/SHA-256 wspólnego klucza dodane.
- [ ] Authentication → Sign-in method: **Email/Password** i **Google** włączone.
- [ ] `firebase.webClientId` = klient OAuth typu **Web** (nie Android) z tego samego projektu.
- [ ] Ograniczenia klucza API (Google Cloud Console → Credentials): Identity Toolkit API + Token Service API; ewentualnie ograniczenie do aplikacji Android (package + SHA-1).
- [ ] Authorized domains — bez zmian (REST API nie używa przekierowań).
- [ ] `google-services.json` **nie jest potrzebny** — aplikacja używa REST API, nie SDK Firebase. Nie dodawać, dopóki nie wchodzi FCM (§9).

### 4.3 Konta testowe

- Trener i klient założeni na telefonie przez rejestrację (albo konta demo powiązane skryptem). Syntetyczne dane, bez prawdziwych danych zdrowotnych (CLAUDE.md §7).
- Relacja trener–klient przez link/kod zaproszenia.

---

## 5. Specyfika fizycznego urządzenia

### 5.1 Instalacja

| Sposób | Kiedy |
|---|---|
| **USB + adb**: tryb dewelopera → debugowanie USB → `./gradlew … :androidApp:installDebug` | Własny telefon dewelopera. |
| **Firebase App Distribution** (darmowe, ten sam projekt) — wgranie APK, zaproszenie testerów e-mailem | Telefony reszty zespołu i prowadzącego. Wymaga wspólnego klucza (§4.1). |
| Plik APK (Drive/komunikator) + „Instaluj z nieznanych źródeł” | Awaryjnie. |

Minimalny Android: 8.0 (`minSdk = 26`). Google sign-in wymaga Google Play Services na telefonie.

### 5.2 Kamera i wideo techniki

- Nagranie przez aparat systemowy i `FileProvider` (`${applicationId}.fileprovider`) — sprawdzić na 2 producentach (np. Samsung + Pixel/Xiaomi), bo aplikacje aparatu różnie obsługują `EXTRA_OUTPUT`.
- Filmy z prawdziwego aparatu są duże (1080p/4K, HEVC). Serwer przyjmuje tylko **MP4** (`MediaLimits.allowedContentTypes`) — sprawdzić limit rozmiaru vs. typowe 30 s nagranie, i czy HEVC w kontenerze MP4 odtwarza się na telefonie trenera.
- Upload po LTE: sprawdzić postęp, przerwanie sieci w trakcie i wznowienie (kolejka `technique_post`).
- ALB: idle timeout 300 s jest już ustawiony; duży upload na wolnym łączu — sprawdzić, czy nie zrywa.

### 5.3 Link zaproszenia

- `trainingapp://join/KOD` otwiera aplikację, jeśli link jest klikalny (np. w Chrome, Gmail). W wielu komunikatorach nie jest.
- Na teraz: udostępniany tekst powinien zawierać **sam kod** obok linku, żeby klient mógł go wpisać ręcznie w „Mam kod od trenera”. Sprawdzić, czy treść share sheet już to robi.
- Docelowo (z domeną, §2.2 B): link `https://<domena>/join/KOD` + Android App Links (`assetlinks.json` z SHA-256 klucza) albo prosta strona przekierowująca na `trainingapp://`.

### 5.4 Powiadomienia i timer przerwy

- Android 13+: zgoda `POST_NOTIFICATIONS` — sprawdzić pierwszą prośbę i odmowę.
- Android 12+: `SCHEDULE_EXACT_ALARM` — na Android 14 domyślnie **odmówione** dla nowych instalacji; aplikacja ma fallback na alarm niedokładny. Sprawdzić, jak bardzo się spóźnia przy wygaszonym ekranie.
- Oszczędzanie baterii producentów (Xiaomi MIUI, Samsung „uśpione aplikacje”) — test z zablokowanym ekranem przez 2–3 min.

### 5.5 Sieć i offline

- Przełączanie Wi-Fi ↔ LTE, tryb samolotowy w trakcie logowania serii → serie zapisane lokalnie, po powrocie synchronizacja bez duplikatów.
- WebSocket czatu (`/v1/ws`) po zmianie sieci i po wyjściu z tła — czy się wznawia.
- Zabicie procesu w trakcie treningu (zamknięcie z listy ostatnich) → powrót do tego samego stanu, timer liczony od zapisanego końca.

### 5.6 Ekran i dostępność

- Mały ekran (~5,5”), duża czcionka systemowa, tryb gestów vs. przyciski nawigacji, notch / wycięcie — insety, klawiatura przy formularzach (CLAUDE.md §5, §6).
- Tryb ciemny systemu — aplikacja ma tylko jasny motyw; sprawdzić, że nic nie robi się nieczytelne.

---

## 6. Kolejność prac (etapy)

| Etap | Zadanie | Wynik / kryterium | Kto |
|---|---|---|---|
| **P0** | Decyzje R1–R3 (§8) | Zapisane w tym pliku | zespół |
| **P1** | Serwer: `AUTH_MODE=firebase`, `FIREBASE_PROJECT_ID`, nowa rewizja, deploy (§2.1) | `/health` 200; logowanie Firebase z emulatora przeciw AWS działa | backend |
| **P2** | Wspólny keystore, `signingConfigs`, SHA-1/256 w Firebase, `trainer.backend` z `local.properties` (§3.2, §4) | Ten sam APK instaluje się na telefonach kilku osób; Google sign-in działa | android |
| **P3** | Pierwsza instalacja na telefonie (debug + ALB po HTTP) | Rejestracja, logowanie, Start trenera i klienta ładują dane z AWS | wszyscy |
| **P4** | Trwałe media: S3 (albo EFS) (§2.3) | Film wgrany przed redeployem odtwarza się po redeployu | backend |
| **P5** | Przejście checklisty funkcji na telefonie (§7) | Każdy wiersz ✓ albo zgłoszony błąd | wszyscy |
| **P6** | Poprawki specyficzne dla urządzeń (aparat, alarmy, insety, link zaproszenia) | Zamknięte zgłoszenia z P5 | właściciele ekranów |
| **P7** | CloudFront przed ALB (§2.2 C), `PUBLIC_BASE_URL` na adres CloudFront, build release/showcase; opcjonalnie App Links | Release APK działa po HTTPS bez wyjątku cleartext | backend + android |
| **P8** | Firebase App Distribution dla zespołu i prowadzącego; aktualizacja README / CLAUDE.md §10 (nowe ustawienia, deploy) | Instrukcja „jak zainstalować” w README | android |

Szacunek: P1–P3 ~1 dzień, P4 1–2 dni (S3) albo kilka godzin (EFS), P5–P6 1–2 dni, P7 ~1 dzień.

---

## 7. Checklista funkcji na telefonie (P5)

Środowisko: build debug przeciw AWS, Firebase, dwa telefony (albo telefon + emulator) — trener i klient.

**Konto**
- [ ] Rejestracja e-mail (trener, klient) · logowanie · wylogowanie · ponowne uruchomienie aplikacji zachowuje sesję
- [ ] Google sign-in na APK z wspólnym kluczem
- [ ] Brak sieci przy logowaniu → komunikat offline, nie sukces

**Gość**
- [ ] Przeglądanie trenerów, siłowni, cen bez logowania

**Trener**
- [ ] Start: następna sesja, „Wymaga reakcji”, płatności tygodnia, historia z obecnością
- [ ] Kalendarz: dzień/tydzień, akceptacja/odrzucenie prośby, blokada czasu
- [ ] Podopieczni: link/kod zaproszenia (udostępnienie przez komunikator), karta klienta, notatki, archiwum
- [ ] Plany: edytor, biblioteka ćwiczeń, przypisanie planu klientowi
- [ ] Profil: dane, galeria zdjęć (upload z telefonu), siłownie, godziny pracy
- [ ] Czat 1:1, odpowiedź na wideo techniki, „Oznacz jako przejrzane”
- [ ] Szczegóły treningu: plan vs wynik

**Klient**
- [ ] Dołączenie do trenera kodem / linkiem
- [ ] Prośba o sesję + płatność (fake: potwierdzenie po ~3 s; Stripe: PaymentSheet)
- [ ] Anulowanie z opłatą wg polityki (świeży quote z serwera)
- [ ] Dzisiejszy plan, logowanie serii, timer przerwy z powiadomieniem przy zablokowanym ekranie
- [ ] Trening offline (tryb samolotowy) → synchronizacja bez duplikatów
- [ ] Nagranie wideo techniki aparatem → upload po LTE → widoczne u trenera → odtwarzanie
- [ ] Historia, rekordy, pomiary, portfel, zgody/udostępnianie danych

**Odporność**
- [ ] Zabicie procesu w trakcie treningu i uploadu
- [ ] Redeploy serwera w trakcie → aplikacja wraca po chwili; media nadal dostępne (po P4)

---

## 8. Decyzje do podjęcia

| # | Pytanie | Decyzja (2026-12-02) |
|---|---|---|
| R1 | Serwer AWS: tylko Firebase czy dalej `dev`? | **Tylko Firebase** (§2.1). Testy serwera lokalnie zostają na `dev`. |
| R2 | Płatności na telefonie: fake czy Stripe test mode? | **Mock (fake provider)** — brak `PAYMENT_PROVIDER` w task definition. |
| R3 | HTTPS teraz czy później? | **Domena od AWS bez kupowania: CloudFront** przed ALB (`https://<id>.cloudfront.net`, darmowy certyfikat) — §2.2 wariant C. |
| R4 | Media: S3 czy EFS? | **S3** (bucket i uprawnienia już są). |
| R5 | Kto trzyma wspólny keystore i jak go przekazujemy? | Otwarte. Propozycja: jedna osoba generuje, plik + hasła w menedżerze haseł zespołu, nigdy w repo. |

## 9. Ryzyka i rzeczy świadomie pominięte

- **FCM push** — nie jest zrobione ani w aplikacji, ani w serwerze (zaślepka w `Worker.kt`). Na telefonie nowe wiadomości/prośby pojawią się po odświeżeniu lub przez WebSocket, gdy aplikacja jest otwarta. Jeśli zespół chce powiadomień: `google-services.json`, Firebase Messaging w `androidApp`, rejestracja tokenu przez istniejące `PUT /v1/me/push-tokens/{token}`, konto serwisowe FCM w Parameter Store, wysyłka w workerze (tylko „odśwież”, bez treści — §7 prywatność). Osobny plan.
- **HTTP do ALB** — tokeny i dane prywatne idą niezaszyfrowane. Akceptowalne wyłącznie na danych syntetycznych w fazie uczelnianej.
- **Pojedynczy task ECS** — redeploy = krótka przerwa; nie wdrażać w trakcie prezentacji.
- **Koszt** — EFS / domena / dłuższe działanie RDS; pilnować budżetu z kroku 1 przewodnika AWS.
- **Adres ALB zaszyty w `network_security_config_debug.xml`** — po odtworzeniu ALB trzeba przebudować APK.

---

## 10. Status prac (2026-12-02)

| Etap | Stan |
|---|---|
| P1 | **Kod gotowy:** `server/aws/task-api.json` ma `AUTH_MODE=firebase` i `FIREBASE_PROJECT_ID`. **Czeka na wdrożenie w konsoli AWS** (§11). |
| P2 | **Gotowe w buildzie:** `trainer.backend` czytany też z `local.properties`; opcjonalny wspólny klucz (`signing.*` w `local.properties`, §12); `versionCode` = liczba commitów, więc nowszy APK instaluje się na starszy. Brakuje: wygenerowania klucza i dodania SHA-1/SHA-256 w Firebase (R5). |
| P3 | APK debug wskazujący na ALB buduje się (`androidApp/build/outputs/apk/debug/androidApp-debug.apk`). Nie testowany na telefonie przed P1. |
| P4 | **Kod gotowy:** `S3ObjectStorage` (media klienta i czatu: wznawialny upload na lokalny staging, po ukończeniu jeden `PutObject`, odczyt przez lokalny cache ≤ 2 GB) i `S3MediaStorage` (uploady trenera), włączane zmienną `MEDIA_BUCKET`. Testy: `S3StorageTest` (bucket w pamięci). **Czeka na wdrożenie** (nowy obraz + `MEDIA_BUCKET`). Nie testowane na prawdziwym S3. |
| §5.3 | Wiadomość z zaproszeniem zawiera teraz link **i kod** (`Code: XXX`). |
| P7 | CloudFront — instrukcja w §11 (krok C), do wykonania w konsoli. |

## 11. Instrukcja dla osoby z dostępem do AWS

Pełna wersja z uzasadnieniem każdego kroku: [aws-deploy-real-device.md](aws-deploy-real-device.md). Poniżej skrót.

Region zawsze **eu-central-1 (Frankfurt)**. Kroki A i B robi się razem (jedno wdrożenie).

**A. Nowy obraz serwera (zawiera zapis do S3)** — na komputerze z Dockerem i skonfigurowanym `aws configure`, z gałęzi z tymi zmianami:
```bash
aws ecr get-login-password --region eu-central-1 | docker login --username AWS --password-stdin <account-id>.dkr.ecr.eu-central-1.amazonaws.com
./gradlew -Ptrainer.ui=false :server:installDist
docker buildx build --platform linux/arm64 -t <account-id>.dkr.ecr.eu-central-1.amazonaws.com/trainer-backend:latest --push server
```

**B. Nowa rewizja task definition** — ECS → Task definitions → `trainer-api` → najnowsza rewizja → Create new revision → kontener `api` → Environment variables:
- `AUTH_MODE` = `firebase` (było `dev`)
- dodać `FIREBASE_PROJECT_ID` = `trainer-app-5a5cd`
- dodać `MEDIA_BUCKET` = nazwa bucketa z kroku 4 przewodnika (`trainer-showcase-media-…`)
- Create → ECS → Clusters → `trainer-cluster` → Services → usługa API → Update service → najnowsza rewizja + **Force new deployment**.
- Sprawdzić: `http://<alb>/health` → 200; w CloudWatch `/ecs/trainer-api` brak błędów `S3Exception` / `AccessDenied`. Wgrać film z aplikacji → w S3 pojawia się obiekt `media/<uuid>`.

**C. HTTPS przez CloudFront (P7, można później)** — CloudFront → Create distribution:
- Origin domain: DNS ALB (`trainer-alb-….elb.amazonaws.com`), Protocol: **HTTP only**, port 80.
- Viewer protocol policy: **Redirect HTTP to HTTPS**. Allowed HTTP methods: **GET, HEAD, OPTIONS, PUT, POST, PATCH, DELETE**.
- Cache policy: **CachingDisabled**. Origin request policy: **AllViewerExceptHostHeader**.
- Origin → Response timeout: **60** s. WAF: wyłączony (koszt).
- Po utworzeniu (ok. 5–10 min) adres `https://<id>.cloudfront.net` → `/health` → 200.
- Task definition: `PUBLIC_BASE_URL` = `https://<id>.cloudfront.net`, nowa rewizja + Force new deployment.
- Przekazać adres zespołowi: APK budujemy z `trainer.backend=https://<id>.cloudfront.net`; wtedy działa też `assembleRelease`.

## 12. Wspólny klucz podpisu (R5)

Jedna osoba, raz (JDK ma `keytool`):
```powershell
keytool -genkeypair -v -keystore trainer-shared.jks -alias trainer -keyalg RSA -keysize 2048 -validity 10000
keytool -list -v -keystore trainer-shared.jks -alias trainer   # SHA1 i SHA256 → Firebase Console → Android app pl.trainerapp → Add fingerprint
```
Plik `trainer-shared.jks` i hasła przekazać zespołowi poza repo. Każdy dopisuje do swojego `local.properties`:
```properties
signing.storeFile=C:/ścieżka/do/trainer-shared.jks
signing.storePassword=...
signing.keyAlias=trainer
signing.keyPassword=...
```
Bez tych wpisów build działa jak dotąd (lokalny klucz debug). Uwaga: pierwsza instalacja APK z nowym kluczem na telefonie, na którym jest wersja z innym kluczem, wymaga odinstalowania starej.
