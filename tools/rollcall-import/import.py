"""Разовый перенос бесед и студентов прежнего RollcallBot (storage/*.yml) в базу MadiEasy.

    py tools/rollcall-import/import.py <папка storage> > "$HOME/rollcall-import.sql"

SQL выполняется в базе бота после первого запуска сервера с перекличками (таблицы создаёт он).
Повторный запуск безопасен: уже заведённых бесед и студентов не трогает. Беседа помечается
покинутой: она оживёт, когда бота добавят, а если за 30 дней не добавят – удалится, как написано
в политике конфиденциальности. Незавершённые переклички не переносятся. Файл с результатом –
персональные данные: держать вне репозитория (он публичный), после импорта удалить. Нужен PyYAML.
"""
import json
import re
import sys
from datetime import datetime
from pathlib import Path

import yaml

sys.stdout.reconfigure(encoding="utf-8", newline="\n")
BUTTONS = {"HERE": ("HERE", "✅ Я на паре"), "NOTHEREREASON": ("REASON", "🤒 Я болею (ув. причина)"), "NOTHERE": ("ABSENT", "❌ Я не на паре")}


def q(value):
    return "NULL" if value is None else "'" + str(value).replace("\x00", "").replace("'", "''") + "'"


def birthdate(raw):
    """01.01.1970 и раньше прежний бот считал «не указана»."""
    try:
        date = datetime.strptime(str(raw), "%d.%m.%Y").date()
    except ValueError:
        return None
    return date.isoformat() if date.year > 1970 or (date.month, date.day) != (1, 1) and date.year == 1970 else None


def settings(raw):
    out = {}
    timer = raw.get("timer")
    if isinstance(timer, int):
        out["timer"] = 0 if timer == -1 else min(max(timer, 30), 90)
    if raw.get("message"):
        out["message"] = str(raw["message"])
    if raw.get("birthdays") is not None:
        out["birthdays"] = bool(raw["birthdays"])
    buttons = raw.get("buttons") or dict(zip(BUTTONS, raw.get("buttonNames") or []))
    # Стандартные тексты не переносим: у прошедшей пары бот задаёт вопрос другими словами.
    custom = {BUTTONS[k][0]: str(v) for k, v in buttons.items() if k in BUTTONS and v and v != BUTTONS[k][1]}
    if custom:
        out["buttons"] = custom
    return out


def main(folder):
    chats = students = 0
    print("BEGIN;")
    for file in sorted(Path(folder).glob("*.yml")):
        if not re.fullmatch(r"-?\d+", file.stem):
            continue
        data = yaml.safe_load(file.read_text(encoding="utf-8")) or {}
        chat = int(file.stem)
        print("INSERT INTO bot_chats (platform, chat_id, title, settings, left_at) VALUES "
              f"('telegram', {chat}, {q(data.get('name') or '')}, {q(json.dumps(settings(data.get('settings') or {}), ensure_ascii=False))}, now()) "
              "ON CONFLICT DO NOTHING;")
        chats += 1
        for position, (user, s) in enumerate((data.get("students") or {}).items(), 1):
            s = s if isinstance(s, dict) else {"name": s}
            print("INSERT INTO bot_students (platform, chat_id, user_id, name, birthdate, position) VALUES "
                  f"('telegram', {chat}, {int(user)}, {q(s.get('name') or user)}, {q(birthdate(s.get('birthdate')))}, {position}) "
                  "ON CONFLICT DO NOTHING;")
            students += 1
    print("COMMIT;")
    print(f"Бесед: {chats}, студентов: {students}", file=sys.stderr)


if __name__ == "__main__":
    main(sys.argv[1])
