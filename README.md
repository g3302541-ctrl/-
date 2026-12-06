# GhostCandyEggs — исходники плагина

Отдельный Gradle-проект Java-плагина `GhostCandyEggs` для Paper 1.21.4 / Java 21.

## Сборка на GitHub

1. Создай пустой GitHub-репозиторий.
2. Загрузи **содержимое этой папки** в корень репозитория (папки `.github` и `src`, а также `build.gradle` и `settings.gradle`).
3. Открой вкладку **Actions**. Workflow `Build GhostCandyEggs` автоматически соберёт проект после `push`; его также можно запустить вручную.
4. Открой завершённый запуск workflow и скачай артефакт `GhostCandyEggs`. Внутри будет `GhostCandyEggs-1.0.0.jar`.

## Что находится в репозитории

- `src/main/java/` — Java-исходник плагина.
- `src/main/resources/plugin.yml` — регистрация плагина и команды `/egg`.
- `src/main/resources/config.yml` — настройки по умолчанию.
- `.github/workflows/build.yml` — автоматическая сборка JAR.
- `build.gradle`, `settings.gradle` — Gradle-конфигурация.

## Требования сервера

- Paper 1.21.4
- Java 21
- EcoPets, PlayerPoints, PlaceholderAPI и DeluxeMenus (интеграции подключаются мягкими зависимостями/командами)

Этот репозиторий содержит **только исходники GhostCandyEggs**. Ресурспак и конфиги EcoPets/Eco/DeluxeMenus в него не включены. Для правильного внешнего вида предметов на сервере отдельно потребуется установить соответствующий ресурспак и настроить предметные модели.

JAR не хранится в репозитории: GitHub Actions собирает его в артефакт после запуска workflow.
