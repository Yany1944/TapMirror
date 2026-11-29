# Making a release

[По-русски ниже](#как-выпустить-версию)

1. Set the new version in two places:
   - `android/app/build.gradle.kts`: increase `versionCode` by one and set `versionName`;
   - `windows/src/AssemblyInfo.cs`: all three version lines.
2. Move the "Unreleased" notes in [CHANGELOG.md](../CHANGELOG.md) under the new version with today's date, in both languages.
3. Make sure `android\keystore.properties` points to the release key (see the comment in `android/app/build.gradle.kts`). Every release must be signed with the same key, or phones can't update.
4. Run `build.cmd`. It writes `dist\TapMirror.apk`, `dist\TapMirror.exe` and `dist\SHA256SUMS.txt`.
5. Install both on a phone and a PC and do one full session.
6. Commit, then tag: `git tag v0.1.0` and `git push origin main --tags`.
7. On GitHub: Releases → Draft a new release → choose the tag. Paste the version's notes from the changelog, and attach the three files from `dist\`. Keep the file names as they are: the README links to `releases/latest/download/TapMirror.apk` and `TapMirror.exe`.
8. For versions below 1.0, tick "Set as a pre-release" only if it's experimental; otherwise leave it as the latest release so the download links work.

## Release from GitHub

Anyone with write access can start it; nothing is signed until the owner approves.

1. Set the version and move the changelog notes (steps 1 and 2 above), push to `main`, test the build.
2. Actions → release → Run workflow (branch `main`). It builds both programs without the key.
3. The owner gets a request: the run → Review deployments → release → Approve. **Before approving**, look at what changed since the last release (`https://github.com/Yany1944/TapMirror/compare/v<last>...main`), above all in `.github/` and `android/gradle*`: whoever changes the workflow on `main` could read the key in an approved run. If anything there is unexpected, reject.
4. The run signs the APK, checks that the certificate is the usual one, and publishes the release with the notes from the changelog.

The key is in the `release` environment (Settings → Environments → release): `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Don't put them in the repository secrets: any workflow could read those without approval. Never send the key to anyone, and keep a backup: without it no phone can update.

To test the key without releasing, tick "Check only" when starting the workflow. It needs the same approval.

APKs from the `build` workflow have a random debug key. They are for testing only and can't be installed over a release.

---

# Как выпустить версию

1. Укажите новую версию в двух местах:
   - `android/app/build.gradle.kts`: увеличьте `versionCode` на один и задайте `versionName`;
   - `windows/src/AssemblyInfo.cs`: все три строки с версией.
2. Перенесите заметки из «Unreleased» в [CHANGELOG.md](../CHANGELOG.md) под новую версию с сегодняшней датой, на обоих языках.
3. Проверьте, что `android\keystore.properties` указывает на ключ выпуска (см. комментарий в `android/app/build.gradle.kts`). Все выпуски должны быть подписаны одним ключом, иначе телефоны не смогут обновиться.
4. Запустите `build.cmd`. Он создаст `dist\TapMirror.apk`, `dist\TapMirror.exe` и `dist\SHA256SUMS.txt`.
5. Установите оба файла на телефон и компьютер и проверьте один полный сеанс.
6. Сделайте коммит и тег: `git tag v0.1.0` и `git push origin main --tags`.
7. На GitHub: Releases → Draft a new release → выберите тег. Вставьте заметки к версии из changelog и приложите три файла из `dist\`. Не меняйте имена файлов: README ссылается на `releases/latest/download/TapMirror.apk` и `TapMirror.exe`.
8. Для версий до 1.0 отмечайте «Set as a pre-release», только если версия экспериментальная; иначе оставьте её последним выпуском, чтобы ссылки на скачивание работали.

## Выпуск через GitHub

Запустить может любой с правом записи, но ничего не подписывается, пока владелец не одобрит.

1. Укажите версию и перенесите заметки (пункты 1 и 2 выше), отправьте в `main`, проверьте сборку.
2. Actions → release → Run workflow (ветка `main`). Обе программы соберутся без ключа.
3. Владелец получит запрос: запуск → Review deployments → release → Approve. **Перед одобрением** посмотрите, что изменилось с прошлого выпуска (`https://github.com/Yany1944/TapMirror/compare/v<прошлая>...main`), прежде всего в `.github/` и `android/gradle*`: тот, кто изменит workflow в `main`, сможет прочитать ключ в одобренном запуске. Если там что-то неожиданное, отклоните.
4. Запуск подпишет APK, проверит, что сертификат прежний, и опубликует выпуск с заметками из changelog.

Ключ хранится в окружении `release` (Settings → Environments → release): `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Не добавляйте их в секреты репозитория: их прочитает любой workflow без одобрения. Никому не отправляйте ключ и храните его копию: без него телефоны не смогут обновиться.

Чтобы проверить ключ без выпуска, отметьте «Check only» при запуске. Одобрение нужно такое же.

APK из workflow `build` подписаны случайным отладочным ключом. Они только для проверки и поверх выпуска не ставятся.
