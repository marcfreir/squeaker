# Release checklist

## 1. Automated checks (about 3 minutes)

```bash
./scripts/check.sh
```

Runs every test, renders the screenshots and builds the Linux packages. Look through `app/build/screenshots/*.png`: every screen should look right.

## 2. Hands-on test with two profiles

Install the package you just built (`sudo apt install ./app/build/compose/binaries/main/deb/squeaker_*.deb`), then start two profiles from two terminals:

```bash
/opt/squeaker/bin/Squeaker --data ~/.squeaker-test-a --port 47800
/opt/squeaker/bin/Squeaker --data ~/.squeaker-test-b --port 47801
```

(With the tar.gz instead: `Squeaker/bin/Squeaker`. Remove the old test folders first, so you also test a fresh first run.)

| # | Check | Pass when |
|---|---|---|
| 1 | Create a vault in each profile | Unlock takes about a second, no error |
| 2 | Add each other with invite codes | Both show as Online within ~15 s |
| 3 | Send text both ways | ✓ → ✓✓ → light-blue ✓✓ when the chat is opened |
| 4 | Typing | "… is typing…" appears and disappears |
| 5 | Nudge | Both windows shake and the receiver hears the buzz; a second Nudge right away shows "Wait…" |
| 6 | Custom Nudge sound | Settings → Choose… an MP3, then Test; the next Nudge plays it |
| 7 | Busy | Set B to Busy: B's window no longer shakes or buzzes |
| 8 | Send a photo | B clicks Download, then Open shows the image |
| 9 | Send a big file (1 GB+), close B halfway, reopen, Files → ▶ | Resumes from where it stopped |
| 10 | Close B, send 3 messages, reopen B | All 3 arrive, in order |
| 11 | Delete for everyone | The message disappears in both windows |
| 12 | Safety number | Same 60 digits in both; "They match" marks the contact verified |
| 13 | Wrong passphrase | "That passphrase doesn't unlock this database." |
| 14 | Settings → Compact, Backup | Toasts appear; a backup file is created |
| 15 | Community (add a third profile on port 47802) | Posts and a shared file reach both members |
| 16 | Settings footer | Shows the version number, not "development build" |

## 3. Other systems

Run **Actions → Build installers → Run workflow** on GitHub. When it's green, download the Windows and macOS installers from the run page and try them (or ask a friend). Check that:

- the app installs and opens,
- the icon is the bat,
- you can chat with your Linux machine.

## 4. Publish

```bash
git tag -a v1.0.0-beta.1 -m "Squeaker 1.0.0 beta 1"
git push origin v1.0.0-beta.1
```

The workflow builds everything again and creates a **draft** release with the installers, `SHA256SUMS.txt` and the notes from `docs/releases/v1.0.0-beta.1.md`. Open **Releases** on GitHub, review the draft, and click **Publish release**.

For the next release, add `docs/releases/<tag>.md` and an entry in `CHANGELOG.md` before tagging.
