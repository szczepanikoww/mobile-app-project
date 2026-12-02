# Co trzeba zrobić na AWS, żeby aplikacja działała na telefonie

Dla: osoby z dostępem do konta AWS projektu · 2026-12-02 · kontekst: [real-device.md](real-device.md)

**Po co to wszystko:** aplikacja ma działać na prawdziwym telefonie z serwerem na AWS. Kod jest gotowy (gałąź `convert_app_to_real_phone`), ale serwer na AWS nie czyta ustawień z repozytorium: działa na **obrazie Dockera w ECR** i na **task definition zapisanej w ECS**. Dlatego zmiany trzeba przenieść na AWS ręcznie, a może to zrobić tylko ktoś zalogowany do konta.

Region zawsze **eu-central-1 (Frankfurt)** — sprawdź w prawym górnym rogu konsoli przed każdym krokiem.

| Krok | Co | Czas | Obowiązkowy |
|---|---|---|---|
| 0 | Dostęp dla kolegi (użytkownik IAM) | 2 min | nie, ale zdejmuje z ciebie kolejne wdrożenia |
| A | Nowy obraz serwera | 10 min | **tak** |
| B | Nowa rewizja task definition + wdrożenie | 10 min | **tak** |
| C | HTTPS przez CloudFront | 15 min + czekanie | nie (można później) |

Kroki A i B robi się razem: jedno wdrożenie.

---

## 0. (Opcjonalnie) Daj dostęp osobie, która robi migrację na telefon

**Dlaczego:** wtedy kroki A–C i każde kolejne wdrożenie może robić ona sama, bez angażowania ciebie. Przewodnik AWS ([aws-setup-guide.md](../aws-setup-guide.md) krok 0) i tak zakłada konto IAM dla każdego członka zespołu.

1. **IAM → Users → Create user**, zaznacz **Provide user access to the AWS Management Console**.
2. Dodaj do grupy `trainer-admins`.
3. Przekaż login i hasło startowe (nie przez publiczny kanał). Ta osoba sama dodaje sobie MFA.

Jeśli to zrobisz, dalsze kroki możesz zostawić jej.

---

## A. Zbuduj i wypchnij nowy obraz serwera

**Dlaczego:** serwer dostał nowy kod — zapis filmów i zdjęć do **S3**. Dotąd media były zapisywane na dysku kontenera Fargate, a ten dysk jest kasowany przy każdym wdrożeniu i restarcie: wszystkie wgrane filmy techniki i zdjęcia znikały. Stary obraz tego kodu nie ma, więc samo zmienienie ustawień (krok B) nie wystarczy.

**Warunek:** zmiany z gałęzi `convert_app_to_real_phone` są wypchnięte na GitHuba (najlepiej po merge do `main`). Obraz buduje się z kodu na twoim komputerze, więc najpierw `git pull` tej gałęzi.

Potrzebne: Docker, AWS CLI v2 skonfigurowane (`aws configure`, region `eu-central-1`), JDK 17 lub 21 (nie 25).

```bash
git checkout convert_app_to_real_phone   # albo main po merge
git pull

aws ecr get-login-password --region eu-central-1 | docker login --username AWS --password-stdin <account-id>.dkr.ecr.eu-central-1.amazonaws.com

./gradlew -Ptrainer.ui=false :server:installDist
docker buildx build --platform linux/arm64 -t <account-id>.dkr.ecr.eu-central-1.amazonaws.com/trainer-backend:latest --push server
```

`--platform linux/arm64` jest konieczne, bo task działa na ARM64 (Graviton). Obraz zbudowany dla x86 nie wystartuje.

---

## B. Nowa rewizja task definition i wdrożenie

**ECS → Task definitions → `trainer-api`** → zaznacz najnowszą rewizję → **Create new revision** → kontener `api` → **Environment variables**:

| Zmienna | Wartość | Dlaczego |
|---|---|---|
| `AUTH_MODE` | zmień `dev` → **`firebase`** | Aplikacja loguje użytkowników przez Firebase i wysyła serwerowi token Firebase. Serwer w trybie `dev` przyjmuje tylko tokeny demo `dev.<nazwa>` i każdy token Firebase odrzuca (`401`) — na telefonie nie dałoby się zalogować. Decyzja zespołu: na AWS tylko Firebase. |
| `FIREBASE_PROJECT_ID` | dodaj: **`trainer-app-5a5cd`** | Serwer sprawdza, czy token wystawił **nasz** projekt Firebase. Bez tej zmiennej porównuje z domyślnym `demo-trainer` i odrzuca każdy prawdziwy token. To nie jest sekret. |
| `MEDIA_BUCKET` | dodaj: **nazwa bucketa z kroku 4 przewodnika** (`trainer-showcase-media-…`, S3 → Buckets) | Włącza zapis mediów do S3 (kod z kroku A). Bez niej serwer dalej pisze na dysk kontenera i filmy znikają przy wdrożeniu. Rola `trainerTaskRole` ma już uprawnienia do tego bucketa (krok 8 przewodnika), więc nie trzeba żadnych kluczy. |

Reszty zmiennych nie ruszaj. **Create.**

Potem **ECS → Clusters → `trainer-cluster` → Services →** usługa API → **Update service**:
- Task definition revision: **najnowsza**,
- zaznacz **Force new deployment** (żeby ECS pobrał nowy obraz `latest`),
- **Update**. Po 2–3 minutach nowy task jest **Running**, stary znika.

**Dlaczego nowa rewizja, a nie edycja:** w ECS task definition się nie edytuje — każda zmiana to nowa rewizja, a usługa musi dostać polecenie, żeby jej użyła.

### Sprawdzenie

1. Przeglądarka: `http://trainer-alb-1746874997.eu-central-1.elb.amazonaws.com/health` → odpowiedź `200`.
2. **CloudWatch → Log groups → `/ecs/trainer-api`**, najnowszy strumień: serwer wystartował, brak `S3Exception`, `AccessDenied`, `Unknown TRAINER_PROFILE`.
3. Z aplikacji na telefonie: rejestracja nowego konta → loguje się. Wgranie filmu techniki → w **S3 → bucket** pojawia się obiekt `media/<uuid>`.
4. Jeśli w logach jest `AccessDenied` przy S3: sprawdź, czy nazwa w `MEDIA_BUCKET` zgadza się z bucketem w polityce `media-bucket-access` roli `trainerTaskRole`.

### Skutek uboczny, o którym trzeba wiedzieć

Stare konta demo (`trener@example.com`, `klient@example.com` z dowolnym hasłem) **przestaną działać** na AWS, bo nie mają konta w Firebase. Albo zakładacie nowe konta przez rejestrację w aplikacji, albo podpinacie konta demo do Firebase skryptem `tools/firebase-link-trainers.ps1` (opis w [firebase-auth.md](firebase-auth.md) §7). Aplikacje zbudowane w trybie `dev` też przestaną się łączyć z AWS — to zamierzone.

### Wycofanie

Gdyby coś poszło źle: **Update service** → wybierz poprzednią rewizję task definition → **Force new deployment**. Baza danych się nie zmienia (ten krok nie dodaje migracji), więc powrót jest bezpieczny. Uwaga: poprzednia rewizja wraca do trybu `dev` i zapisu na dysk.

---

## C. (Później) HTTPS przez CloudFront

**Dlaczego:** dziś serwer jest dostępny tylko po zwykłym HTTP (`http://trainer-alb-…`). To znaczy, że:
- hasła/tokeny logowania i prywatne dane idą przez internet niezaszyfrowane,
- Android blokuje HTTP w wersji **release** aplikacji — działa tylko wersja debug, w której jest wyjątek na adres ALB,
- dla samego adresu `*.elb.amazonaws.com` AWS nie wyda certyfikatu HTTPS.

CloudFront daje darmowy adres `https://<id>.cloudfront.net` z certyfikatem AWS, bez kupowania domeny.

**CloudFront → Create distribution:**

| Ustawienie | Wartość | Dlaczego |
|---|---|---|
| Origin domain | DNS ALB: `trainer-alb-1746874997.eu-central-1.elb.amazonaws.com` | CloudFront przekazuje ruch do naszego load balancera. |
| Origin protocol | **HTTP only**, port 80 | ALB nie ma HTTPS; szyfrowany jest odcinek telefon ↔ CloudFront. |
| Viewer protocol policy | **Redirect HTTP to HTTPS** | Aplikacja zawsze trafia na HTTPS. |
| Allowed HTTP methods | **GET, HEAD, OPTIONS, PUT, POST, PATCH, DELETE** | API używa wszystkich (upload filmu to `PATCH`, miniatura `PUT`). Domyślne GET/HEAD zablokowałyby większość aplikacji. |
| Cache policy | **CachingDisabled** | To API z prywatnymi danymi — nic nie może być cache'owane i podane innemu użytkownikowi. |
| Origin request policy | **AllViewerExceptHostHeader** | Przekazuje nagłówek `Authorization` (token logowania), parametry i treść żądania. Bez tego serwer nie widzi, kto jest zalogowany. |
| Origin response timeout | **60** s | Wysyłanie dłuższych filmów i potwierdzanie płatności trwa dłużej niż domyślne 30 s. |
| WAF | wyłączony | Kosztuje, a w fazie uczelnianej nie jest potrzebny. |

**Create**, poczekaj 5–10 minut aż status będzie **Enabled**, sprawdź `https://<id>.cloudfront.net/health` → `200`.

Potem nowa rewizja task definition z **`PUBLIC_BASE_URL` = `https://<id>.cloudfront.net`** i **Force new deployment**.
**Dlaczego:** serwer wstawia ten adres w linki do odtwarzania filmów. Ze starym adresem HTTP filmy nie odtworzą się w wersji release.

Na koniec **przekaż zespołowi adres `https://<id>.cloudfront.net`** — aplikację budujemy wtedy z `trainer.backend=https://<id>.cloudfront.net`.

Stary adres HTTP ALB dalej działa, więc wcześniej zainstalowane wersje debug nie przestają działać od razu.

---

## Podsumowanie dla zespołu po wykonaniu

Odpisz na kanale zespołu:
- [ ] A + B zrobione, rewizja `trainer-api:<numer>`, `/health` = 200
- [ ] nazwa bucketa ustawiona w `MEDIA_BUCKET`
- [ ] (jeśli C) adres CloudFront: `https://….cloudfront.net`
- [ ] (jeśli 0) login IAM przekazany
