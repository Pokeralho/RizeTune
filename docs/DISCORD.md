**English** · [Português (Brasil)](DISCORD.pt-BR.md)

# Discord: show what you are listening to

The RizeTune desktop app shows the current song on your Discord profile ("Listening to RizeTune"), with title,
artist, album, cover and the time bar. The app talks directly to the Discord client running on the same computer
(through Discord's local channel, with no SDK and no server). It works in both desktop editions (server and Local),
not in the browser.

## Setup (once, takes a minute)

Discord requires a registered "application" to show the activity. It is free and needs nothing but your account.

1. Open <https://discord.com/developers/applications> and sign in with your Discord account.
2. Click **New Application**, name it **RizeTune** and confirm. The name shows up as "Listening to RizeTune".
3. On the **General Information** page, copy the **Application ID** (digits only).
4. Under **Rich Presence › Art Assets**, click **Add Image(s)**, upload the logo `packages/brand/icon-1024.png`
   from this repository and name it **`rizetune`** (exactly like that). It can take a few minutes to take effect.
5. In RizeTune, open **Ajustes › Discord** (Settings), paste the ID into **ID do aplicativo do Discord** (Discord
   application ID) and click **Salvar** (Save).

Done: with Discord open, the status changes to **Conectado** (Connected) and the song appears on your profile.

## Options

- **Mostrar no Discord o que estou ouvindo** (show what I am listening to on Discord): turns everything on or off.
- **Esconder quando pausado** (hide when paused): without it, a paused song shows as "Pausado" (Paused), without the
  time bar.

## What is sent

Only to the Discord client on this computer: song title, artist, album, duration and, for songs from the internet,
the public cover (Deezer / YouTube) and an "Ouvir no YouTube" (Listen on YouTube) button. Never file paths, your
server address or covers from your library. For local songs the RizeTune logo appears instead of the cover.

## Troubleshooting

- **Discord closed**: open Discord on the computer (the desktop app, not the browser version). RizeTune connects by
  itself within a minute.
- **Discord rejected the ID**: check that you copied the Application ID (not the Public Key) and save again.
- **It does not show on the profile**: in Discord › Settings › Activity Privacy, turn on
  "Share my activity".
- **The logo does not show**: the asset must be named exactly `rizetune`.

## For people who publish a build of the app

Fill in `DEFAULT_CLIENT_ID` in `apps/desktop/src-tauri/src/discord.rs` with the ID of the official application. Then
nobody needs to go through the steps above: when the field in Ajustes is empty, the app uses that ID.
