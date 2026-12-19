# Проверяемая модель границ Reminder

Это отдельная сборка Kotlin/JVM для проверки [целевой архитектуры](../../architecture.md). Она не включена в settings.gradle.kts приложения и не попадает в APK. Внутри — контракты, снимки данных и примеры связывания. Реализаций Room, Android-компонентов, проигрывателя, Compose и бизнес-правил здесь нет.

Из корня репозитория с JDK 17 выполнить команду.

```sh
./gradlew -p docs/architecture/contracts check
```

[settings.gradle.kts](settings.gradle.kts) определяет 11 модулей. Родитель `:platform` группирует три адаптера и не содержит исходного кода. [build.gradle.kts](build.gradle.kts) включает explicitApi, трактует предупреждения как ошибки и сравнивает прямые зависимости и видимые при компиляции модули со списком разрешённых. Модель использует Kotlin 2.3.21 и kotlinx-coroutines-core 1.11.0. Gradle Wrapper берётся из корня репозитория.

| Модуль | Основные объявления | Назначение |
| --- | --- | --- |
| `:domain` | [Model.kt](domain/Model.kt) | Форма состояния и решений для проверки границы ядра |
| `:api` | [Commands.kt](api/Commands.kt), [Queries.kt](api/Queries.kt), [SystemEvents.kt](api/SystemEvents.kt) | Команды пользователя, наблюдаемые данные и входы ОС |
| `:ports` | [Storage.kt](ports/Storage.kt), [Delivery.kt](ports/Delivery.kt) | Транзакции, эффекты и результаты адаптеров |
| `:application` | [Assembly.kt](application/Assembly.kt), [Execution.kt](application/Execution.kt), [DecisionMapping.kt](application/DecisionMapping.kt) | Сборка сценариев, порядок выполнения и преобразования |
| `:storage` | [Storage.kt](storage/Storage.kt) | Открытие баз и этапы импорта |
| `:platform:scheduler` | [AlarmTransport.kt](platform/scheduler/AlarmTransport.kt) | Системные регистрации и разбор события |
| `:platform:signal` | [SignalAdapter.kt](platform/signal/SignalAdapter.kt) | Ресурсы воспроизведения и уведомления |
| `:platform:access` | [Settings.kt](platform/access/Settings.kt) | Проверки возможностей и назначения настроек |
| `:ui` | [ScreenContracts.kt](ui/ScreenContracts.kt) | Состояние, события и навигация |
| `:widget` | [Widget.kt](widget/Widget.kt) | Размеры, действия и рендер |
| `:app` | [Composition.kt](app/Composition.kt) | Пример сборки runtime и преобразования типов без зависимости от домена |

Для проверки запрета в экспериментальной копии графа добавить экспорт проекта `:ports` из `:api` через конфигурацию api, не меняя разрешённый список. Задачи `:api:checkBoundary` и `:ui:checkBoundary` должны отклонить прямую и транзитивную связь соответственно. В штатной сборке такой зависимости нет.

При переносе в рабочее приложение включить аналогичные проверки его реальных вариантов сборки. Kotlin-типы модели описывают форму данных. Например, Long в поле версии не заменяет проверку положительности и монотонности доменным конструктором. Status, ошибки и бизнес-переходы согласуются с [инвариантами домена](../domain.md).

Проверка двух схем на SQLite запускается отдельно. См. [хранилище](../storage.md). Успешная компиляция не означает выполнения [проверок на Android](../host.md).
