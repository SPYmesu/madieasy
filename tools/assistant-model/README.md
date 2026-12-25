# Модель помощника и поиска по базе знаний

[sergeyzh/rubert-mini-frida](https://huggingface.co/sergeyzh/rubert-mini-frida), лицензия MIT: превращает
короткий русский текст в вектор из 312 чисел, близкие по смыслу тексты дают близкие вектора. Текст она не
сочиняет и работает на самом сервере. Две задачи: понять вопрос боту, если не сработали правила
(`server/.../assistant`), и добавить смысл к поиску по словам (`server/.../kb/KnowledgeService.kt`).

Сервер ищет `model.int8.onnx` (32,5 МБ) и `vocab.txt` в `MATERIALS_DIR/model`. Файлов нет или они не
загрузились – правила бота и поиск по словам работают без них.

## Почему она

90 вопросов с известными ответами, доля вопросов, где верная запись первая и среди первых трёх:

| Поиск | Первая | Среди трёх | Файл |
|---|---|---|---|
| только слова (BM25), как раньше | 0,39 | 0,56 | – |
| rubert-tiny2 | 0,40 | 0,59 | 29 МБ |
| rubert-tiny-turbo | 0,60 | 0,71 | 29 МБ |
| multilingual-e5-small | 0,64 | 0,80 | 118 МБ |
| rubert-mini-uncased | 0,66 | 0,80 | 37 МБ |
| rubert-mini-frida | 0,74 | 0,89 | 32,5 МБ |
| **rubert-mini-frida + слова** | **0,79** | **0,88** | 32,5 МБ |

На JVM 21 с `-Xmx384m` и двумя ядрами: память процесса больше на 85–100 МБ, поиск 10 мс, вектора базы
считаются при старте около 20 секунд в фоне.

## Как собрать

Python 3.12+, отдельное окружение:

```bash
pip install torch transformers onnx onnxruntime
hf download sergeyzh/rubert-mini-frida --revision bca23f9a824edac256234f60193345cf299356e1 --local-dir src
python tools/assistant-model/export.py src model
```

Контрольные суммы (SHA-256) файлов, на которых сделаны замеры:

```
b353f893aa8f81fe34da9e63f03c000ad8236cf29876067bf3d0c2a6aef21594  model.int8.onnx
922e683050fe99b6c458e2cde448bd7e090846afe5f4a66db5207b139d5a226f  vocab.txt
```

## Как проверить

```bash
./gradlew :server:test -PassistantModel=<каталог модели>          # вместе с тестами на смысл
./gradlew :server:knowledgeEval -Pkb=<kb.jsonl и eval.jsonl> -PassistantModel=<каталог модели>
```

На Windows нужен JDK со свежей `msvcp140.dll` (Liberica 25 подходит): с Oracle JDK 21 ONNX Runtime роняет JVM.
