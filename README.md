# NFD Messages

SMS und MMS für Android 11+ und GrapheneOS. Ohne Internet, ohne Google-Dienste, ohne Konto.

**Stand:** 0.4, frühe Testversion. Richte gleich die Sicherung ein.

- Chats nach Tagen, wichtige oben angepinnt, Archiv, Entwürfe
- Codes und Firmen stehen getrennt unter „Services“. Codes lassen sich mit einem Tipp kopieren, auch aus der Benachrichtigung
- Bilder gehen scharf über WhatsApp, Mail oder eine andere App. MMS lässt sich in den Einstellungen einschalten
- Bilder empfangen, Gruppen, zwei SIM-Karten, Zustellberichte
- Später senden: den Sendeknopf halten. War das Handy zur Zeit aus, wird vorher gefragt
- An Nachrichten erinnern lassen, weiterleiten, aus der Benachrichtigung antworten
- Nummern, Links, Mailadressen und Straßen sind antippbar
- Mehrere auswählen: halten und ziehen. Suche, Papierkorb, Rückgängig
- Gesperrte Nummern stehen in der Sperrliste von Android und gelten auch in NFD Phone
- Widget mit den neuesten Nachrichten
- Tägliche Sicherung mit Bildern in einen Ordner, im Format von „SMS Backup & Restore“. Import solcher Dateien

## Gut zu wissen

- Die Nachrichten bleiben im Speicher von Android. Beim Wechsel zu einer anderen App sind sie noch da.
- SMS sind nicht verschlüsselt, das kann keine App ändern. RCS gibt Android für andere Apps nicht frei.
- Die Sicherung ist nicht verschlüsselt. Wähle einen Ordner, den nur du lesen kannst.

## Installieren und aktualisieren

In [Obtainium](https://github.com/ImranR98/Obtainium) "Add App" wählen und diese Adresse eintragen:

```
https://github.com/NFD-Joel/NFD-Messages
```

## Geplant

Abgleich mit eigenem Server (Docker).

## Wo was steht

- `core/`: Codes erkennen, MMS lesen und schreiben, Sicherung. Ohne Android, mit Tests
- `data/`: Nachrichten, Kontakte, Papierkorb, Widget
- `sms/`: Senden, Empfangen, Benachrichtigungen, Wecker
- `ui/`: Bildschirme
- `app.properties`: Name, ID, Version, erlaubte Berechtigungen

Aufbau und Regeln aller Apps: [Profil der NFD-Apps](https://github.com/NFD-Joel/app-template/blob/main/NFD-APPS.md).
