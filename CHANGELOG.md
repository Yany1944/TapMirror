# Changelog

All notable changes are listed here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org/).

Изменения по-русски указаны под каждой версией.

## [Unreleased]

## [0.7.3] - 2026-12-28

### Fixed

- Search didn't find the PC on a new network with a VPN on the phone that apps can't bypass: some VPN apps sent the questions to all addresses to the first one. Now every address is asked from a socket of its own. / Поиск не находил ПК в новой сети, если на телефоне включён VPN, который приложения не могут обойти: некоторые VPN отправляли запросы ко всем адресам на первый из них. Теперь каждый адрес опрашивается через отдельное соединение.

## [0.7.2] - 2026-12-27

### Changed

- Pulling the cable out ends mirroring. It no longer starts again by itself, over the cable or over Wi-Fi. / Если отключить кабель, трансляция заканчивается. Сама она больше не запускается заново ни по кабелю, ни по Wi-Fi.

## [0.7.1] - 2026-12-27

### Changed

- With a cable connected, Auto no longer goes over Wi-Fi silently: the phone says why the cable isn't used, for example that TapMirror on the PC is too old. A PC with an older TapMirror than the phone offers its update at once, not at the next daily check. / Если кабель подключён, «Авто» больше не уходит на Wi-Fi молча: телефон пишет, почему не по кабелю, например что TapMirror на ПК слишком старый. ПК, на котором TapMirror старее, чем на телефоне, сразу предлагает обновиться, а не ждёт ежедневной проверки.

### Fixed

- Auto could choose Wi-Fi with the cable connected if you started again right after mirroring over Wi-Fi with root: USB is gone for a moment then, and now the phone waits for it. / «Авто» могло выбрать Wi-Fi при подключённом кабеле, если начать заново сразу после трансляции по Wi-Fi с root: USB в этот момент ненадолго пропадает, и теперь телефон его ждёт.

## [0.7.0] - 2026-12-27

### Added

- Mirroring by cable, started from the phone: "Connection" on the Mirror tab, next to the video codec. Auto uses the cable if it goes to your PC, otherwise Wi-Fi; or choose only Wi-Fi or only the cable. With a cable nothing listens on the network, and with USB debugging already on, neither root nor the special permission is needed. Wi-Fi is still used to find the PC. Update both apps. / Трансляция по кабелю, запускается с телефона: «Подключение» на вкладке «Экран», рядом с видеокодеком. «Авто» использует кабель, если он подключён к вашему ПК, иначе Wi-Fi; можно выбрать только Wi-Fi или только кабель. По кабелю adb не открывается в сеть, а если отладка по USB уже включена, не нужны ни root, ни особое разрешение. Найти ПК по-прежнему помогает Wi-Fi. Обновите оба приложения.

## [0.6.4] - 2026-12-24

### Fixed

- Mirroring could hang in "Connecting" when it was started again soon after stopping. The ending session disconnected the phone and stopped the adb server under the new one, and scrcpy 5.0.1 then hangs instead of exiting. Now an ending session leaves a newer one alone, and TapMirror notices the failed start at once and connects again. / Трансляция могла зависнуть на «Подключении», если запустить её снова сразу после остановки. Завершающаяся сессия отключала телефон и останавливала сервер adb у новой, а scrcpy 5.0.1 после этого зависает и не закрывается. Теперь старая сессия новую не трогает, а TapMirror сразу замечает неудачный запуск и подключается ещё раз.
- If a repeated pairing was confirmed only on the PC, the phone kept its old key, and the PC ignored its commands without a word: "Your PC" stayed offline. Now the old key works until the phone uses the new one, and with a key the PC doesn't know the phone asks to pair again. / Если повторное сопряжение подтвердили только на ПК, у телефона оставался старый ключ, и ПК молча пропускал его команды: раздел «Ваш ПК» не подключался. Теперь старый ключ работает, пока телефон не перейдёт на новый, а с незнакомым ПК ключом телефон предлагает выполнить сопряжение заново.
- The phone no longer waits forever if the root command hangs (limit 15 seconds) or the PC never opens the picture (limit 2 minutes): it shows an error. / Телефон больше не ждёт бесконечно, если зависла команда root (предел 15 секунд) или ПК так и не открыл экран (предел 2 минуты): он показывает ошибку.

## [0.6.3] - 2026-12-21

### Changed

- The "Keep the phone awake while mirroring" switch is gone. The phone now stays awake only with "Turn the phone screen off", and it does that itself with a screen wake lock, on battery too. Otherwise it locks after the screen timeout as usual. / Переключателя «Не давать телефону засыпать» больше нет. Телефон теперь не засыпает только в режиме «Гасить экран телефона», и делает это сам, в том числе без зарядки. В остальных случаях он, как обычно, блокируется по тайм-ауту экрана.

### Fixed

- After mirroring the phone could stay with "Stay awake" (Developer options) turned on: on charge its screen then never went off or to the always-on display. scrcpy's `--stay-awake` changes that system setting and doesn't always get to put it back. TapMirror no longer uses it with phones on 0.6.3; with older phones the PC uses it only with the screen off. If the phone already has it on, turn it off once in Developer options. / После трансляции на телефоне мог остаться включённым режим «Не выключать экран» (в настройках для разработчиков): на зарядке экран тогда не гас и не уходил в AOD. Опция scrcpy `--stay-awake` меняет эту системную настройку и не всегда успевает её вернуть. С телефоном на 0.6.3 TapMirror её больше не использует, со старыми версиями ПК включает её только вместе с «Гасить экран». Если режим уже остался включённым, выключите его один раз в настройках для разработчиков.

## [0.6.2] - 2026-12-09

### Fixed

- Mirroring without root failed ("adb couldn't connect: no answer", "unknown host service" when pairing) when another program had already started an old adb on the PC (phone managers, emulators). TapMirror's adb used that old server, which can't do Wireless debugging. Now TapMirror notices it and runs its own adb server on port 27198; the PC bug report shows which adb server is on port 5037. / Трансляция без root не работала («adb couldn't connect: no answer», «unknown host service» при сопряжении), если на ПК уже был запущен старый adb другой программы (менеджеры телефонов, эмуляторы). adb TapMirror работал через этот старый сервер, а он не умеет отладку по Wi-Fi. Теперь TapMirror это замечает и запускает свой сервер adb на порту 27198; в отчёте с ПК видно, чей сервер adb занимает порт 5037.

## [0.6.1] - 2026-12-09

### Changed

- Switches have the classic iOS shape: a 51 x 31 track with a round knob. / Переключатели в классической форме iOS: дорожка 51 x 31 с круглым бегунком.
- Simpler, shorter texts in Settings. / Тексты в настройках стали проще и короче.
- The notes under lists have more space above them. / Подписи под списками отодвинуты от них.

### Fixed

- Without root, mirroring could fail with "Wireless debugging didn't start on the phone" while it had started: the PC looked for its port over mDNS, which a firewall or the network can hide. Now the phone finds its own port and sends it to the PC; the PC still searches itself for older phones. The bug report also says whether the phone sees its Wireless debugging. Update both apps. / Без root трансляция могла падать с ошибкой «Wireless debugging didn't start», хотя отладка включилась: ПК искал её порт через mDNS, а брандмауэр или сеть могут это скрыть. Теперь телефон сам находит свой порт и передаёт его ПК; для старых версий телефона ПК по-прежнему ищет сам. В отчёте об ошибке теперь видно, видит ли телефон свою отладку по Wi-Fi. Обновите оба приложения.
- A short value like "60" in a list sat in the middle of the row instead of at the right edge. / Короткое значение вроде «60» стояло в середине строки, а не у правого края.

## [0.6.0] - 2026-12-09

### Changed

- The phone app has the look of iOS 27, following Apple's iOS 27 design kit: inset lists with rounded corners, large titles, a floating tab bar, wider switches, pop-up menus with up-down arrows and capsule buttons. Light and dark. / Приложение на телефоне выглядит как iOS 27, по набору дизайна Apple для iOS 27: списки со скруглёнными углами, крупные заголовки, плавающая панель вкладок, широкие переключатели, выпадающие меню со стрелками вверх-вниз и кнопки-капсулы. Светлая и тёмная тема.
- Settings → Your PC shows the PC as one row: name, address and whether it answers. Searching is now "Choose another PC": the phone already finds its PC by itself after the network or the address changes. When a search finds several PCs, they are listed with a checkmark on the chosen one. / Настройки → Ваш ПК показывают ПК одной строкой: имя, адрес и отвечает ли он. Поиск теперь называется «Выбрать другой ПК»: телефон и так сам находит свой ПК после смены сети или адреса. Если поиск нашёл несколько ПК, они показаны списком с галочкой у выбранного.

### Fixed

- On Android 11 and 12 the app called Java methods that exist only from Android 13: sending any message to the PC and checking root could crash it. / На Android 11 и 12 приложение вызывало методы Java, которые есть только с Android 13: любое сообщение на ПК и проверка root могли привести к вылету.
- Windows showed "adb.exe - Application Error 0xc0000142" when it shut down while the phone was mirrored: TapMirror started adb to clean up after the mirror while Windows was closing. It no longer starts adb then. / Windows показывала «adb.exe - Ошибка приложения 0xc0000142» при выключении во время трансляции: TapMirror запускал adb для уборки после трансляции, когда Windows уже закрывалась. Теперь в это время adb не запускается.
- The adb server that the mirror starts could keep TapMirror's TCP port 27199 after TapMirror closed, and a closed screen connection could stay open for the phone. / Сервер adb, который запускается для трансляции, мог удерживать TCP-порт 27199 после закрытия TapMirror, а закрытое соединение экрана могло оставаться открытым для телефона.

## [0.5.0] - 2026-11-30

**Update both apps**: control from another network needs 0.5.0 on the phone and on the PC. / **Обновите оба приложения**: для управления из другой сети нужна версия 0.5.0 на телефоне и на ПК.

### Added

- Control the PC from anywhere (mobile data, another Wi-Fi) through the home router that is already set up for waking the PC over SSH: the status, shut down, sleep, restart, lock, touchpad and media work as at home. The router opens an SSH tunnel to TapMirror on the PC, so no ports need to be forwarded. First tap "Check connection" in the router settings at home, so the phone learns the router's key. The screen still needs the home network. By limon. The status line says "connected through the router". If the PC doesn't answer, the card says whether it's off or on without TapMirror answering. / Управление ПК откуда угодно (мобильный интернет, чужой Wi-Fi) через домашний роутер, уже настроенный для включения ПК по SSH: статус, выключение, сон, перезагрузка, блокировка, тачпад и медиа работают как дома. Роутер открывает SSH-туннель до TapMirror на ПК, пробрасывать порты не нужно. Сначала дома нажмите «Проверить подключение» в настройках роутера, чтобы телефон запомнил ключ роутера. Экрану по-прежнему нужна домашняя сеть. Автор - limon. В строке статуса написано «на связи через роутер». Если ПК не отвечает, карточка подсказывает, выключен он или включён, но TapMirror не отвечает.

### Changed

- The PC app listens on TCP port 27199 from the start (before, only while the screen was shown), so the router can reach it. Only sealed messages of paired phones go through it. / Приложение на ПК слушает TCP-порт 27199 сразу после запуска (раньше только во время показа экрана), чтобы роутер мог до него достучаться. Через него проходят только зашифрованные сообщения сопряжённых телефонов.

### Fixed

- A command whose answer got lost could run twice if other commands came in between. / Команда, ответ на которую потерялся, могла выполниться дважды, если между попытками приходили другие команды.
- After looking for the PC on another network, the phone could keep a wrong address for it. / После поиска ПК в другой сети телефон мог запомнить для него неверный адрес.

## [0.4.2] - 2026-11-29

If you installed a test build named 0.4.1 on the phone, uninstall it first and pair again: it was signed with another key, so Android can't update it. From 0.4.0 and older it updates as usual. / Если на телефоне стоит тестовая сборка 0.4.1, сначала удалите её, а потом выполните сопряжение заново: она подписана другим ключом, и Android не может её обновить. С 0.4.0 и старше обновляется как обычно.

### Fixed

- Looking for an offline PC again every few seconds no longer moves things on the screen. / Повторный поиск недоступного ПК каждые несколько секунд больше не сдвигает элементы на экране.
- Against the test builds 0.4.1: the app crashed when the PC stopped answering. / По сравнению с тестовыми сборками 0.4.1: приложение вылетало, когда ПК переставал отвечать.

### Changed

- The PC tab keeps the Power section (turn on, lock, sleep, restart, shut down) under the "doesn't answer" card, so "Turn on" (Wake-on-LAN or through the router over SSH) is within reach from any network. By limon. / Вкладка «ПК» оставляет раздел «Питание» (включить, блокировка, сон, перезагрузка, выключить) под карточкой «не отвечает», поэтому «Включить» (Wake-on-LAN или через роутер по SSH) доступно из любой сети. Автор - limon.

## [0.4.0] - 2026-11-29

**Update both apps**: pairing needs 0.4.0 on the phone and on the PC. Existing pairings keep working. / **Обновите оба приложения**: для сопряжения нужна версия 0.4.0 на телефоне и на ПК. Уже выполненные сопряжения работают.

### Security

- The pairing code could be forged by someone who intercepts traffic on the network during pairing. Now the phone commits to its key before it sees the PC's, the code is confirmed on both screens, and attempts are limited. If you paired on a network you don't trust, remove the phone (tray menu → Phones) and pair again. / Код сопряжения мог подделать тот, кто перехватывает трафик в сети во время сопряжения. Теперь телефон фиксирует свой ключ до того, как увидит ключ ПК, код подтверждается на обоих экранах, а число попыток ограничено. Если вы сопрягали в сети, которой не доверяете, удалите телефон (меню в трее → Phones) и выполните сопряжение заново.

### Added

- Screen mode: resolution (from 854 × 480 to the PC's own) and frame rate (15, 30, 60 or 90) in Settings. Meanwhile the phone's display switches to a fitting refresh rate. / Режим экрана: разрешение (от 854 × 480 до родного) и частота кадров (15, 30, 60 или 90) в настройках. На это время экран телефона переключается на подходящую частоту обновления.

### Changed

- The PC screen is captured through the GPU (DXGI Desktop Duplication) and scaled by our own code, so the PC can deliver 60 frames per second and more instead of about 20 (measured on one PC: 90 at 720p, about 70 at 1080p, about 60 at 1440p). What arrives depends on the Wi-Fi and the phone; that isn't measured yet. Where that can't work, the old way is used. / Экран ПК захватывается через видеокарту (DXGI Desktop Duplication) и уменьшается собственным кодом, поэтому ПК успевает 60 и больше кадров в секунду вместо примерно 20 (измерено на одном ПК: 90 при 720p, около 70 при 1080p, около 60 при 1440p). Сколько дойдёт, зависит от Wi-Fi и телефона; это пока не измерено. Где это не работает, используется прежний способ.

## [0.3.2] - 2026-11-29

### Fixed

- When the phone doesn't accept the PC's adb key (never paired, or Windows was reinstalled), mirroring without root failed with only "adb couldn't connect: failed to connect to …". Now the phone explains it, and the PC opens the pairing window, where the code alone is enough: the address is found by itself. / Если телефон не принимает ключ adb этого ПК (не было сопряжения или Windows переустановлена), трансляция без root завершалась лишь сообщением «adb couldn't connect: failed to connect to …». Теперь телефон объясняет причину, а ПК открывает окно сопряжения, где достаточно ввести код: адрес находится сам.
- The PC could take a phone that had stopped answering for a connected one, because adb says "already connected" for an attempt that is still hanging. / ПК мог счесть подключённым телефон, который перестал отвечать: adb пишет «already connected» и для зависшей попытки.

## [0.3.1] - 2026-11-28

### Changed

- The PC tab shows the wake button where it's easy to find: "Turn on" is the first tile under Power, and when the PC doesn't answer, "Wake up the PC" is the main button of the card. Before, it was only a small second button there and the tile in the shade. / Кнопку включения на вкладке «ПК» теперь легко найти: «Включить» - первая плитка в «Питании», а когда ПК не отвечает, «Разбудить ПК» - главная кнопка карточки. Раньше она была только второстепенной кнопкой там и плиткой в шторке.

## [0.3.0] - 2026-11-28

### Added

- Turning the PC on from any network: the phone asks the home router over SSH to send the wake packet (ether-wake), next to the usual Wake-on-LAN on the home network. Settings → "Turning on the PC" → "Through the router": address, port, login, password or key, command, and a connection check. The password and key are stored encrypted (Android Keystore); the router's key is remembered on the first connection and checked every time after. Based on [limcore-wol](https://github.com/l-limon-l/limcore-wol) by limon. / Включение ПК из любой сети: телефон просит домашний роутер по SSH отправить сигнал пробуждения (ether-wake), вместе с обычным Wake-on-LAN в домашней сети. Настройки → «Включение ПК» → «Через роутер»: адрес, порт, логин, пароль или ключ, команда и проверка подключения. Пароль и ключ хранятся зашифрованными (Android Keystore); ключ роутера запоминается при первом подключении и проверяется каждый раз. По мотивам [limcore-wol](https://github.com/l-limon-l/limcore-wol) от limon.
- Wake-on-LAN by hand: MAC, broadcast address and port, for when the automatic ones aren't enough. / Wake-on-LAN вручную: MAC, широковещательный адрес и порт, если автоматических недостаточно.
- Quick Settings tiles "Turn on PC" and "Turn off PC" (asks first). / Плитки «Включить ПК» и «Выключить ПК» (с подтверждением).

### Changed

- The PC app is unchanged apart from the version number. / Программа на ПК не изменилась, кроме номера версии.
- The phone app uses its first library, JSch, for SSH; the APK grows to about 0.8 MB. / В приложении появилась первая библиотека, JSch для SSH; APK вырос примерно до 0,8 МБ.

## [0.2.1] - 2026-11-28

### Fixed

- The phone stayed on "needs an update" and pairing asked again and again on the PC when the PC's TapMirror settings had been reset (new PC id). The phone now keeps using the same PC (same address or name) under its new id, with its pairing, so clearing the app's data is no longer needed. / Телефон показывал «нужно обновление», а сопряжение без конца спрашивало на ПК, если настройки TapMirror на ПК сбрасывались (новый id ПК). Теперь телефон узнаёт тот же ПК (по адресу или имени) под новым id и сохраняет сопряжение, очищать данные приложения больше не нужно.
- The PC no longer asks "Pair?" again for a pairing it has just answered. / ПК больше не спрашивает «Сопрячь?» повторно для только что подтверждённого сопряжения.

## [0.2.0] - 2026-11-28

### Added

- Remote control of the PC from the phone, in two new tabs. Pair once (both screens show the same 6-digit code), then every command is encrypted with a key only the phone and the PC know. / Управление ПК с телефона на двух новых вкладках. Сопряжение делается один раз (на обоих экранах один и тот же 6-значный код), дальше каждая команда шифруется ключом, который знают только телефон и ПК.
- PC tab: touchpad (tap to click, tap and hold to drag, two fingers to scroll, two-finger tap for right click), live keyboard, shortcut keys (Esc, arrows, Alt+Tab, Ctrl+C/V/Z, Win+D, Alt+F4 and more), lock, screen off, sleep, restart, shut down, quick apps, Wake-on-LAN for a sleeping PC. / Вкладка «ПК»: тачпад (касание — клик, касание и удержание — перетаскивание, два пальца — прокрутка, касание двумя — правый клик), клавиатура в реальном времени, горячие клавиши (Esc, стрелки, Alt+Tab, Ctrl+C/V/Z, Win+D, Alt+F4 и другие), блокировка, выключение экрана, сон, перезагрузка, выключение, быстрые приложения, пробуждение спящего ПК по Wake-on-LAN.
- Media tab: what plays on the PC (title, artist, cover, app) through the Windows media controls, with a seek bar, play/pause, next/previous, jump back and forward by 5, 10, 15 or 30 seconds (Settings), and PC volume. Works with Spotify, browsers, YouTube, the Media Player and other apps that show in the Windows media overlay. / Вкладка «Медиа»: что играет на ПК (название, исполнитель, обложка, приложение) через медиа-панель Windows, с ползунком, паузой, переключением треков, перемоткой на 5, 10, 15 или 30 секунд (в настройках) и громкостью ПК. Работает со Spotify, браузерами, YouTube, Медиаплеером и другими приложениями, которые видны в медиа-панели Windows.
- Touchpad with the gestures of a Windows laptop: inertial two-finger scrolling (speed follows the touchpad speed), pinch to zoom, two-finger sideways swipe for Back/Forward in browsers and Explorer (can be turned off in Settings), three-finger swipes (app switcher, Task View, desktop), four-finger swipes between virtual desktops, three- and four-finger taps. / Тачпад с жестами ноутбука на Windows: инерционная прокрутка двумя пальцами (скорость как у тачпада), масштаб щипком, свайп двумя пальцами вбок — назад/вперёд в браузерах и проводнике (выключается в настройках), свайпы тремя пальцами (переключение приложений, представление задач, рабочий стол), свайпы четырьмя пальцами между рабочими столами, касания тремя и четырьмя пальцами.
- Window manager on the PC tab: the windows Alt+Tab shows, with icons; tap one to bring it to the front, or minimize it, close it or end its task. / Менеджер окон на вкладке «ПК»: окна как в Alt+Tab, с иконками; касание выводит окно на передний план, также можно свернуть, закрыть или завершить задачу.
- Screen mode on the PC tab: the PC screen on the phone, controlled by touching it (tap clicks there, long press right-clicks, drag drags, two fingers scroll, pinch zooms the picture), with a full-screen landscape view. The picture runs only while it is on screen, and is encrypted. The firewall rule now also allows TCP for it. / Режим «Экран» на вкладке «ПК»: экран ПК на телефоне с управлением касанием (касание - клик в этом месте, долгое - правый клик, перетаскивание, прокрутка двумя пальцами, масштаб щипком) и полноэкранный режим. Изображение передаётся только пока его видно и зашифровано. Правило брандмауэра теперь разрешает и TCP.
- Power, Windows and Quick apps on the PC tab fold up with a tap on their header; folded blocks aren't asked from the PC. / Блоки «Питание», «Окна» и «Быстрые приложения» на вкладке «ПК» сворачиваются касанием заголовка; свёрнутые блоки не запрашиваются у ПК.
- Volume on the Media tab: the PC's overall volume, and an arrow that opens every app with sound, each with its own slider and mute (like the Windows Volume Mixer). / Громкость на вкладке «Медиа»: общая громкость ПК и стрелка, которая открывает все приложения со звуком, у каждого свой ползунок и отключение звука (как микшер громкости Windows).
- "Send to PC" in the Android share menu: a link opens in the PC's browser, other text goes to the PC's clipboard. / «Отправить на ПК» в меню «Поделиться»: ссылка открывается в браузере на ПК, другой текст попадает в буфер обмена ПК.
- PC tray menu: "Quick apps for the phone…" opens the list of apps the phone may start (`%APPDATA%\TapMirror\apps.txt`). / В меню в трее: «Quick apps for the phone…» открывает список приложений, которые может запускать телефон.

### Changed

- New look for the phone app: four tabs at the bottom (Mirror, PC, Media, Settings), grouped cards, light and dark themes. The setup checklist moved to Settings. / Новый вид приложения: четыре вкладки внизу (Экран, ПК, Медиа, Настройки), сгруппированные карточки, светлая и тёмная темы. Чек-лист настройки переехал в «Настройки».
- The PC app needs Windows 10 version 1809 or newer for the Media tab; mirroring works as before. / Для вкладки «Медиа» нужна Windows 10 1809 или новее; трансляция работает как раньше.

## [0.1.2] - 2026-10-29

### Added

- Video toggle: "Mirror phone video to the PC" in the phone app's settings. When turned off, scrcpy runs with `--no-video` for audio-only streaming. / Переключатель «Передавать видео» в настройках приложения. При выключении scrcpy запускается с параметром `--no-video` для трансляции только звука.
- Status notification in the shade indicates "Video transmission disabled" when video streaming is turned off. / В уведомлении в шторке указывается «Передача видео отключена», если трансляция видео выключена.
- App header on the phone shows version and a "Check for updates" button to manually check GitHub for releases. / В верхней шапке приложения на телефоне отображается версия и кнопка «Проверить обновления» для ручной проверки релизов на GitHub.

### Fixed

- Waking phone screen on session stop: when mirroring with "Turn screen off" was stopped from the PC or the phone app, the screen now turns back on reliably. / Включение экрана телефона при завершении: если трансляция с погашением экрана останавливалась с ПК или из приложения на телефоне, экран теперь надёжно включается обратно.

## [0.1.1] - 2026-10-29

### Added

- Updates. The PC app checks GitHub on start and once a day; when a newer release is out it shows a tray notification and an "Update to …" menu item, then downloads the new exe, checks its SHA-256, swaps it in and restarts. "Check for updates" is in the tray menu, and `updates=0` in the ini turns the check off. / Обновления. Программа на ПК проверяет GitHub при запуске и раз в день; если вышла новая версия, показывает уведомление и пункт «Update to …» в меню, затем скачивает новый exe, проверяет SHA-256, заменяет его и перезапускается. В меню есть «Check for updates», а `updates=0` в ini выключает проверку.
- The phone app checks for a newer release when you open it (at most once an hour) and shows a card with "Update" and "What's new". "Update" downloads the APK, checks its SHA-256 and installs it over the current version through Android's installer. / Приложение на телефоне при открытии (не чаще раза в час) проверяет новый выпуск и показывает карточку с кнопками «Обновить» и «Что нового». «Обновить» скачивает APK, проверяет SHA-256 и ставит его поверх текущей версии через установщик Android.
- `TapMirror.exe --check-updates` checks right away and offers the update. / `TapMirror.exe --check-updates` сразу проверяет обновления и предлагает установить.
- [docs/ai-setup.md](docs/ai-setup.md): a setup guide for AI assistants, and an "Easy setup" section in the README with a message to paste into one. / Инструкция для ИИ-помощников и раздел «Быстрая настройка» в README с сообщением, которое достаточно вставить в чат.

### Fixed

- `SHA256SUMS.txt` uses LF line endings, so `sha256sum -c` works on Linux and macOS. / В `SHA256SUMS.txt` переводы строк LF, поэтому `sha256sum -c` работает в Linux и macOS.
- The AI setup guide starts TapMirror through Explorer. Started from an AI tool's own shell (for example the Claude desktop app), it ran in the tool's sandbox, kept its settings in a private copy and closed with the tool. / Инструкция для ИИ запускает TapMirror через Проводник: запущенный из консоли ИИ-инструмента (например, Claude для компьютера), он работал в его «песочнице», хранил настройки в отдельной копии и закрывался вместе с ним.

## [0.1.0] - 2026-10-28

First public version. Tested on one phone and one PC (see "Tested on" in the README), so expect bugs.

### Added

- Phone app with a "Mirror to PC" quick settings tile. Tap to start, tap again to stop.
- Root mode: adb over TCP on port 5555, turned on only for the session.
- No-root mode: Android's Wireless debugging, switched by the app after a one-time permission grant from a PC.
- Debugging is put back as it was after the session, or always turned off, as you choose.
- The session ends by itself within about 12 seconds if the PC stops answering.
- Setup checklist in the app, with a button for each step.
- scrcpy settings on the phone: resolution, bitrate, frame rate, codec, audio, screen off, stay awake.
- "Tile only" mode with TapMirror's notifications turned off.
- "Enter address" for networks where searching can't find the PC, such as behind a VPN that apps can't bypass.
- "Copy info for a bug report" on the phone and on the PC.
- PC tray app: waits for the phone, asks once to allow a new phone, opens scrcpy in front of other windows, starts with Windows.
- PC tray app: downloads scrcpy from GitHub and checks its SHA-256, adds a firewall rule, and helps grant the no-root permission over USB or with a pairing code.
- English and Russian.

<details>
<summary>По-русски</summary>

Первая публичная версия. Проверена на одном телефоне и одном компьютере (см. «На чём проверено» в README), так что ошибки возможны.

- Приложение для телефона с плиткой «Экран на ПК» в шторке. Нажатие запускает трансляцию, повторное останавливает.
- Режим с root: adb по TCP на порту 5555, включается только на время сеанса.
- Режим без root: «Отладка по Wi-Fi», которую приложение переключает само после того, как компьютер один раз выдаст разрешение.
- После сеанса отладка возвращается как была или всегда выключается, на ваш выбор.
- Если компьютер перестал отвечать, сеанс заканчивается сам примерно через 12 секунд.
- Список шагов настройки в приложении с кнопкой для каждого шага.
- Настройки scrcpy на телефоне: разрешение, битрейт, частота кадров, кодек, звук, гашение экрана, запрет сна.
- Режим «только плитка» с выключенными уведомлениями TapMirror.
- «Ввести адрес» для сетей, где поиск не находит ПК, например при VPN, который приложения не могут обойти.
- «Скопировать сведения для отчёта» на телефоне и на компьютере.
- Программа в трее: ждёт телефон, один раз спрашивает разрешение для нового телефона, открывает scrcpy поверх других окон, запускается с Windows.
- Программа в трее: скачивает scrcpy с GitHub с проверкой SHA-256, добавляет правило брандмауэра и помогает выдать разрешение для режима без root по кабелю или по коду сопряжения.
- Английский и русский языки.

</details>

[Unreleased]: https://github.com/Yany1944/TapMirror/compare/v0.7.3...HEAD
[0.7.3]: https://github.com/Yany1944/TapMirror/compare/v0.7.2...v0.7.3
[0.7.2]: https://github.com/Yany1944/TapMirror/compare/v0.7.1...v0.7.2
[0.7.1]: https://github.com/Yany1944/TapMirror/compare/v0.7.0...v0.7.1
[0.7.0]: https://github.com/Yany1944/TapMirror/compare/v0.6.4...v0.7.0
[0.6.4]: https://github.com/Yany1944/TapMirror/compare/v0.6.3...v0.6.4
[0.6.3]: https://github.com/Yany1944/TapMirror/compare/v0.6.2...v0.6.3
[0.6.2]: https://github.com/Yany1944/TapMirror/compare/v0.6.1...v0.6.2
[0.6.1]: https://github.com/Yany1944/TapMirror/compare/v0.6.0...v0.6.1
[0.6.0]: https://github.com/Yany1944/TapMirror/compare/v0.5.0...v0.6.0
[0.1.2]: https://github.com/Yany1944/TapMirror/compare/v0.1.1...v0.1.2
[0.1.1]: https://github.com/Yany1944/TapMirror/compare/v0.1.0...v0.1.1
[0.1.0]: https://github.com/Yany1944/TapMirror/releases/tag/v0.1.0
