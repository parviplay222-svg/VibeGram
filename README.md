# VibeGram

Неофициальный клиент Telegram для Android на основе [exteraGram](https://github.com/exteraSquad/exteraGram) и [Telegram for Android](https://github.com/DrKLO/Telegram). Не связан с Telegram и не одобрен авторами exteraGram.

**Скачать APK:** [последний релиз](https://github.com/parviplay222-svg/VibeGram/releases/latest) · Канал: [@vibe_grammm](https://t.me/vibe_grammm)

Канал: [@vibe_grammm](https://t.me/vibe_grammm) — там выходят готовые APK. Скачивайте приложение только оттуда или из раздела Releases этого репозитория.

## Что умеет

- **Режим призрака** — не видно «в сети», прочтения и «печатает…» не уходят; переключатель посередине нижней панели.
- **Огонёк** — серия дней переписки с человеком, как в TikTok, хранится на телефоне.
- **Архив сообщений** — история правок, сохранение удалённых сообщений, поиск по архиву без интернета.
- **Заглушить собеседника** на время, **фильтры по словам** в уведомлениях и чатах.
- **Экспорт чата** в ZIP (текст + медиа), **зашифрованная резервная копия** настроек и архива.
- **Несколько подарков за раз**, скриншоты в чатах с запретом сохранения (секретные чаты остаются защищёнными).
- Дизайн «Стекло», жидкое стекло, плагины на Python, каталог плагинов, прокси из канала.

Полный список изменений — в [CHANGES.md](CHANGES.md).

## Сборка

```
./build.sh
```

Скрипт спросит `api_id` и `api_hash` — их нужно получить **самому** на https://my.telegram.org (раздел API development tools). Ключей этого проекта в репозитории нет и не будет: каждая сборка использует свои.

Дальше скрипт всё делает сам: ставит JDK, Android SDK и NDK в `~/.vibegram/`, Rust для блокировщика рекламы, создаёт ключ подписи, скачивает зависимости и собирает APK в `out/`. Первая сборка — 30–90 минут, нужно около 40 ГБ на диске и 16 ГБ памяти (Debian/Ubuntu).

- Ключ подписи: `~/.vibegram/vibegram.jks`, пароль — `~/.vibegram/keystore.pass`. Сохраните оба файла: без них нельзя выпустить обновление поверх установленной версии.
- Без своего `google-services.json` ставится заглушка: всё работает, но без push-уведомлений. Свой файл: `VIBE_FIREBASE_JSON=/путь/google-services.json ./build.sh`.
- Без вопросов: `VIBE_API_ID=... VIBE_API_HASH=... ./build.sh`. Без блокировщика рекламы: `VIBE_SKIP_ADBLOCK=1`.
- Бот для сборки на сервере (кидаете ZIP — получаете APK): [Tools/buildbot](Tools/buildbot). Токен бота вводится при установке и в репозиторий не попадает.

### Анализатор плагинов (необязательно)

Готовая нативная библиотека без источника по умолчанию. Чтобы включить, укажите доверенный репозиторий с релизами в `VIBE_ANALYZER_REPO=owner/name` (или `vibe.analyzer.repo` в `local.properties`), либо локальный архив в `VIBE_ANALYZER_DIR`. Без этого проверка плагинов показывает «недоступно».

## Плагины

- **Быстрые фразы (`.vgplugin`)** — текстовые сокращения, формат в [docs/VGPLUGIN.md](docs/VGPLUGIN.md).
- **Python-плагины (`.plugin`)** — движок плагинов Full-сборки, включается в настройках плагинов.

## Тесты без Android SDK

```
python3 tests/test_rules.py
python3 tests/test_clipboard.py
cd plugins-pysdk && python3 -m pytest tests
```

## Благодарности

- [exteraGram](https://github.com/exteraSquad/exteraGram) — основа VibeGram
- [Telegram for Android](https://github.com/DrKLO/Telegram)
- [Catogram](https://github.com/Catogram/Catogram), [Nekogram](https://gitlab.com/Nekogram/Nekogram), [OwlGram](https://github.com/OwlGramDev/OwlGram)

## Лицензия

[GNU General Public License v3.0 or later](LICENSE) с [дополнительными условиями](ADDITIONAL_TERMS.md) exteraGram: пометка «основан на exteraGram» в приложении («Настройки VibeGram → Лицензии и исходный код»), сохранение авторских уведомлений в исходниках, название и логотипы exteraGram не используются.

Если вы распространяете свою сборку, вы обязаны так же открыть её исходный код под GPL v3.
