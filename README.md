# VibeGram — исходники

Неофициальный клиент Telegram для Android. Это предварительная версия: запуск и установка на устройстве не проверены, сборка из этого архива не прогонялась.

## Сборка одной командой

```
./build.sh
```

Скрипт спросит только `api_id` и `api_hash` (их выдают на https://my.telegram.org). Всё остальное он делает сам: ставит JDK и утилиты (на Debian/Ubuntu через apt), Android SDK и NDK в `~/.vibegram/android-sdk`, Rust для блокировщика рекламы. Ещё он создаёт ключ подписи, скачивает зависимости и собирает APK в `out/`. Первая сборка займёт 30–90 минут, нужно около 40 ГБ на диске и 16 ГБ памяти.

- Ключ подписи хранится в `~/.vibegram/vibegram.jks`, пароль — в `~/.vibegram/keystore.pass`. Сохраните оба файла: без них нельзя выпустить обновление поверх установленной версии.
- Без своего `google-services.json` ставится заглушка: приложение работает, но без push-уведомлений. Свой файл: `VIBE_FIREBASE_JSON=/путь/google-services.json ./build.sh`.
- Без запросов: `VIBE_API_ID=... VIBE_API_HASH=... ./build.sh`. Без блокировщика рекламы: `VIBE_SKIP_ADBLOCK=1`.

### Анализатор плагинов (необязательно)

Анализатор проверяет Python-плагины перед установкой. Это готовая нативная библиотека, и источника по умолчанию у неё нет. Чтобы включить анализатор, укажите репозиторий с релизами, которому вы доверяете, в `VIBE_ANALYZER_REPO=owner/name` или `vibe.analyzer.repo` в `local.properties`. Можно вместо этого указать локальный архив в `VIBE_ANALYZER_DIR`. Без этого анализатор не попадёт в сборку, а проверка плагинов будет показывать «недоступно».

## Плагины

- **Быстрые фразы (`.vgplugin`)** — встроенные текстовые сокращения: создание в приложении, установка из файла или из чата, отправка в чат, подстановка в сообщениях и при копировании, плейсхолдеры. Формат и примеры описаны в [docs/VGPLUGIN.md](docs/VGPLUGIN.md).
- **Python-плагины (`.plugin`)** — движок плагинов в Full-сборке. Его нужно включить в настройках плагинов.

## Тесты без Android SDK

```
python3 tests/test_rules.py        # движок быстрых фраз
python3 tests/test_clipboard.py    # очистка ссылок и приватность буфера
cd plugins-pysdk && python3 -m pytest tests
```

## Благодарности

- [Telegram for Android](https://github.com/DrKLO/Telegram)
- [Catogram](https://github.com/Catogram/Catogram)
- [Nekogram](https://gitlab.com/Nekogram/Nekogram)
- [OwlGram](https://github.com/OwlGramDev/OwlGram)

## Лицензия

[GNU General Public License v3.0 or later](LICENSE) с [дополнительными условиями](ADDITIONAL_TERMS.md).
