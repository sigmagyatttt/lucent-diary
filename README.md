# Lucent Дневник

> *Восьмое чудо вайбкода* — школьный дневник и нативный `2×2` виджет в эстетике **Nothing OS 5.0 Lucent** с полной синхронизацией **«Моя школа»**.

[![Latest Release](https://img.shields.io/github/v/release/sigmagyatttt/lucent-diary?include_prereleases&style=flat-square&color=D71921&label=release)](https://github.com/sigmagyatttt/lucent-diary/releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-1B1C1E?style=flat-square)](https://github.com/sigmagyatttt/lucent-diary/releases)
[![Kotlin](https://img.shields.io/badge/Kotlin-Android%20Native-1B1C1E?style=flat-square)](app/src/main/java/com/example/lucentschedule)
[![License: MIT](https://img.shields.io/badge/License-MIT-1B1C1E?style=flat-square)](LICENSE)

---

## Возможности

- **Виджет Nothing OS 5.0 Lucent (`2×2`)** — автоматически подстраивается под цвета обоев (Material You / Dynamic Color, режимы `Авто (обои)`, `Обои + Red`, `Lucent Dark`), показывает текущий и следующий урок, кабинет и точный таймер до звонка.
- **Синхронизация «Моя школа»** — поддержка входа через Госуслуги (ЕПГУ), Московскую область и Москву (МЭШ). Токены шифруются через `AndroidKeyStore`, секреты маскируются в логах.
- **Расписание без боли**:
  - Раскрывающаяся шторка домашнего задания по тапу на урок.
  - Перетаскивание уроков (drag-and-drop по зажатию) с сохранением сетки звонков.
  - Кнопка **«Ко 2-му»** — сдвигает все уроки дня на один слот вперёд без удаления первого урока (и **«Сброс»** возвращает оригинал).
  - Автоподстановка кабинетов, если в «Моей школе» стоит заглушка (`-`), и дедупликация дублей уроков.
- **Оценки и калькулятор среднего балла**:
  - Автообъединение дублирующихся ФГОС-предметов (`Алгебра` + `Алгебра и начала математического анализа`, `Литература` + `Литература 5-9` и т.д.).
  - Встроенный **калькулятор оценок** с весами (`×1`, `×2`, `×3`), целями на `4` и `5`, настраиваемым порогом округления (`,50` / `,60` / `,65`) и расчётом запаса прочности.
- **Автообновления из GitHub Releases** — проверка новых сборок раз в 12 часов и вручную из настроек, безопасная загрузка APK и установка в один тап.

---

## Установка

Скачайте последний `app-release.apk` со страницы [Releases](https://github.com/sigmagyatttt/lucent-diary/releases) и установите на Android 8.0+.  
Начиная с `v1.0.0-rc7`, новые версии прилетают прямо внутри приложения.

---

## Структура проекта

```text
app/src/main/java/com/example/lucentschedule/
├── MainActivity.kt               # Главный экран, вкладки (Расписание / Оценки / ДЗ), drag-and-drop
├── LucentSheets.kt               # Кастомные bottom sheets (редактор, калькулятор, настройки, обновления)
├── LucentMotion.kt               # Плавные анимации и микровзаимодействия
├── ScheduleWidgetProvider.kt     # 2×2 виджет, точные будильники звонков, сокращение «РоВ»
├── WidgetTheme.kt                # Палитры Lucent и динамическая адаптация под обои
├── ScheduleRepository.kt         # Звонки, слоты, сдвиг «Ко 2-му», подстановка кабинетов
├── ScheduleOverridesStore.kt     # Локальные правки и порядок уроков по датам
├── GradeCalculator.kt            # Математика калькулятора оценок и порогов округления
├── AppUpdater.kt                 # Автообновление через GitHub Releases API + FileProvider
└── myschool/
    ├── MySchoolEpguClient.kt     # Клиент Госуслуги / ЕПГУ («Моя школа»)
    ├── MySchoolMesClient.kt      # Клиент МЭШ / Московской области
    ├── MySchoolRepo.kt           # Координация синхронизации, кэш, дедупликация, обогащение ручных правок
    ├── MySchoolAutoSync.kt       # Фоновая синхронизация и уведомления о новых оценках
    ├── MySchoolLoginActivity.kt  # Авторизация через WebView
    ├── MySchoolStore.kt          # Хранение сессии с шифрованием AndroidKeyStore
    ├── MySchoolModels.kt         # Модели данных и консолидация предметов ФГОС
    └── MySchoolHttp.kt           # HTTP-утилиты и маскирование токенов в логах
```

---

## Сборка из исходников

### Требования
- **Android Studio** (с установленным Android SDK API 37)
- **JDK 11+** (для сборки используется bundled JBR из Android Studio)

### Команды

```bash
# Юнит-тесты (48 тестов)
./gradlew testDebugUnitTest

# Android Lint
./gradlew lintDebug

# Сборка Debug APK
./gradlew assembleDebug
```

Для подписанной Release-сборки скопируйте `signing.properties.example` в `signing.properties` (файл в `.gitignore`), положите ваш `.jks` в `app/` и выполните:

```bash
./gradlew assembleRelease
```

---

## История изменений

Подробный список изменений по версиям доступен в [CHANGELOG.md](CHANGELOG.md).

## Авторы и контрибьюторы

- **[@sigmagyatttt](https://github.com/sigmagyatttt)** — автор проекта, идея, тестирование и релизы
- **Antigravity** *(Google DeepMind)* — соавтор (архитектура, Android-код, интеграция «Моя школа», CI/CD)

## Лицензия

[MIT](LICENSE)
