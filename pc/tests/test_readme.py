"""README.txt (C6, plan §2.12 / Ph10; Ph19 A3: a short pointer to Ferry-Guide.html + plain-text essentials): the sections
the user needs, readable width, no hidden test flags."""
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def readme() -> str:
    with open(os.path.join(ROOT, "README.txt"), encoding="utf-8") as f:
        return f.read()


SECTIONS = [
    "1. START FERRY ON THE PC",
    "2. INSTALL THE APP ON YOUR PHONE",
    "3. INSTALL THE APP ON THE FIRE TV",
    "4. PHONE BATTERY SETTINGS",
    "5. EVERYDAY USE",
    "6. UPDATING FERRY",
    "7. TROUBLESHOOTING",
    "8. KEEP THE SAME PC ADDRESS",
    "9. SECURITY NOTE",
    "10. ADVANCED OPTIONS",
    "11. CREDITS AND LICENCES",
]


def test_required_sections_in_order():
    text = readme()
    pos = [text.find(s) for s in SECTIONS]
    assert all(p >= 0 for p in pos), [s for s, p in zip(SECTIONS, pos) if p < 0]
    assert pos == sorted(pos)


def test_width_and_plain_text():
    for n, line in enumerate(readme().splitlines(), 1):
        assert len(line) <= 88, "line %d is %d columns" % (n, len(line))
        assert all(32 <= ord(c) < 127 for c in line), "line %d is not plain ASCII: %r" % (n, line)


def test_no_hidden_flags():
    text = readme()
    for flag in ("--discovery-port", "--data-dir", "--test-free-bytes", "--app-dir", "--install-desktop"):
        assert flag not in text, flag


def test_mentions_what_the_user_needs():
    text = readme()
    for must in ("ferry-log.txt", "8765/app", "Downloader", "adb install", "Downloads\\Phone",
                 "Ferry outbox", "Download/Ferry", "Background power consumption",
                 "Share diagnostics log", "UDP 8765"):
        assert must in text, must
    # Fire OS 8 restarts Ferry after "install unknown apps" is allowed (B72): say "press OK ... once more".
    assert re.search(r"Fire OS 8\).*restarts", text.replace("\n", " "))
    assert "once more" in text


def test_vivo_steps_point_to_the_app():
    """A7 (CO3, U9/F1): the README no longer repeats the old "lock in Recents" steps; it points to the steps the
    app shows (stop card, Settings > Still stopping?), so there is one place to correct."""
    text = " ".join(readme().split())
    assert "pull the Ferry card down" not in text and "Open Recents" not in text
    assert 'Settings > "Still stopping?"' in text


def test_points_to_the_guide_and_2_1_essentials():
    """Ph19 (A3, B4, L7, A1): the guide file and /guide, the TV address /tv, the Z key, the licence."""
    text = readme()
    # 2.2 (M207, Ph26c flip B333): no console any more - "Zip logs to send for help" is the window's Logs button.
    for must in ("Ferry-Guide.html", "8765/guide", "8765/tv", "click \"Zip logs to send for help\"", "ferry-logs-",
                 "LICENSE", "Saurabh Sawhney", "MIT Licence", "Built with", "Claude (Anthropic)", "Feedback"):
        assert must in text, must
    assert len(text.splitlines()) < 160, "README.txt is the short version (the guide has the details)"


def test_guide_and_readme_point_to_the_app_steps_by_their_button_name():
    """A7 re-check R4: the guide and README name the Settings button whose text the app really shows, so the
    pointer can't drift from the app (the steps themselves live only in the app, B212)."""
    values = os.path.join(ROOT, "..", "android", "app", "src", "main", "res", "values")
    guide = os.path.join(ROOT, "..", "docs", "guide", "guide.md")
    if not (os.path.isdir(values) and os.path.exists(guide)):  # the user's zip has neither
        return
    texts = ""                                                    # 2.3 (CP306): strings.xml and strings_*.xml
    for name in sorted(n for n in os.listdir(values) if n.startswith("strings") and n.endswith(".xml")):
        with open(os.path.join(values, name), encoding="utf-8") as f:
            texts += f.read()
    button = re.search(r'<string name="settings_still_stopping">(.*?)</string>', texts).group(1)
    with open(guide, encoding="utf-8") as f:
        text = f.read()
    assert "**%s**" % button in text
    assert "pull its card down" not in text and "Recents lock" not in text
    assert '"%s"' % button in readme()


def test_2_2_install_steps():
    """M207 (Ph26c flip, B333): unzip + Ferry.bat (click Run if Windows asks), no Unblock, no Python to install;
    the install folder, the tray and the manual update by a newer Ferry.bat."""
    text = " ".join(readme().split())
    assert "If Windows asks whether to run Ferry.bat, click Run." in text
    assert "Unblock" not in text and "python.org" not in text and "Ferry self-test.bat" not in text
    for must in ("%LOCALAPPDATA%\\Ferry", "Private networks", "Allow access", "Quit Ferry", "Start with Windows",
                 "An older or the same zip changes nothing"):
        assert must in text, must
