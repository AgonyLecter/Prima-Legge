# Prima Legge

*La prima volta che fai qualcosa, diventa legge.*

Gioco horror per Android in cui il mondo non ha regole finché non le scrivi tu, giocando.
Creato da AgonyApp.

## Come funziona

- La prima volta che usi un verbo (tocca, spingi, colpisci, parla, assaggia) su una cosa, il gioco decide cosa succede. Da quel momento quella è una **legge**, per sempre, in tutte le stanze.
- Anche il telefono è un verbo: capovolgerlo, coprire il sensore di luce, scuoterlo, gridare, stare in silenzio, metterlo in carica, giocare di notte, nasconderlo a faccia in giù, andarsene e tornare. Ognuna di queste cose scrive una **legge del mondo vero**.
- La prima morte scrive la **legge della morte**.
- Tutte le leggi finiscono nel **Codice** (tocca "leggi" in alto a sinistra). Il menu si apre col tasto indietro o toccando il nome della stanza.
- 10 stanze, poi il finale.

## Compilazione

Ogni push su `main` compila l'APK firmato e lo pubblica nelle Release del repository.

- Gioco: `app/src/main/assets/index.html`
- Parte nativa (sensori, microfono, carica, notifiche, cambio icona): `app/src/main/java/com/agonyapp/primalegge/`

Il microfono misura solo il volume: niente viene registrato e nessun dato esce dal telefono.
