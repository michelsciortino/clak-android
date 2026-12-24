# Clak on Android (proposal)

**Status: draft for discussion.** Written against `main` at `e80d47a` (0.4). Of what follows,
a prototype has the hub in a foreground service, the MCP servers, the questions, a test app,
and remote access, which is off until the user turns it on. Claude has
used the test app through it. Remote access was written to be tried, on a branch of a fork: whether it belongs in Clak, and the
security section, are still to be agreed.

## Goal

Run the hub on an Android phone, so that:

1. apps on the phone offer their commands to Clak, as desktop programs do;
2. an agent reaches all of them through **one remote MCP server**, whichever agent it is;
3. the user decides on the phone which app each agent may use, and which commands.

The first real program is a RAW photo editor: the agent reads a small preview, sets the
controls and exports, while the RAW files stay on the phone.

```text
agent  ──HTTPS──▶ tunnel ──▶ Clak for Android ──Binder──▶ app A (photo editor)
                              hub + MCP server └─Binder──▶ app B
                                    │
                                    └─▶ notification: the user allows or denies
```

Out of scope for the first version: agents that run on the phone, `clak` on Android's
command line, MCP servers over stdio, controlling apps that have no Clak extension.

## What we can keep

- **The hub.** It builds for Android and runs on a phone (`crates/clak-android`). Its one
  change is `Hub::connect`, for a connection that doesn't come through the port.
- **The three tools.** `clak-shim` offers `programs`, `commands` and `run`, and they never
  change. A remote server needs exactly this: a new app doesn't change the agent's tool list.
- **Images in results.** The shim already passes them through.
- **The question's link.** `HubOptions::question_link` answers an agent at once while the
  question stays open. A notification can work the same way.
- **The traits.** `Platform`, `ConsentPrompt` and `SecretBox` are where Android plugs in.

## What has to change

### 1. A remote MCP server

`clak-shim` speaks MCP over stdio only. Hosted agents connect from their own servers (Claude's
custom connectors, from Anthropic's), never from the phone itself. So there is a crate, `clak-remote`, with:

- **Streamable HTTP**, behind a tunnel: one request, one JSON answer, no session, no stream;
- **OAuth**: protected resource metadata, authorization server metadata, PKCE with S256,
  Dynamic Client Registration, short access tokens and rotating refresh tokens, as MCP's
  specification asks. Nothing in it is for one agent only; Claude's
  [requirements](https://claude.com/docs/connectors/building/authentication) are among those
  it meets.

Both transports use the same messages and the same three tools (`clak-agent`'s `mcp`).

Agents give a call a limit: Claude, 240 seconds
([limits](https://claude.com/docs/connectors/building)). Clak answers within 200, saying that
it may have been waiting for the user; a question is withdrawn after 120.

**Signing in.** The authorization page is public, so opening it must not be enough:

- it works only for ten minutes after the user chooses "Connect an agent" on the phone, and
  for one sign-in;
- it shows a number, and the user allows the same number in Clak on the phone. No password;
- the question shows where the agent signs in from, which is where the code goes: a site, a
  program on the computer, or an app with links of its own. An agent chooses its name; it can't
  choose this and still receive the code.

An access token lasts an hour, a refresh token thirty days from its last use, and changes at
every use; using an old one ends the access. The file, `remote.json`, has only their hashes.

#### Tunnels

`Remote` knows only the trait `Tunnel`: something that opens, has an address, and gives
connections. A new kind is a file in `clak-remote/src/tunnel`, a line in `tunnel::named`, and its
fields in the app's `Tunnels.kt`. There are two:

| | ngrok | A tunnel of yours |
| --- | --- | --- |
| What it is | ngrok's library, inside Clak | An address, and a port of this phone where Clak listens |
| It needs | An account, its authtoken and its domain | Something on the phone that brings the address to the port |
| The address | The account's, always the same | Yours |
| Who can read what passes | ngrok | Whoever ends the encryption |

**Cloudflare** goes with the second one. Its named tunnels have a stable address and need a
domain on Cloudflare; the quick ones need nothing, but change address each time, and the agent
would have to be connected again. `cloudflared` runs on the phone, for example in Termux, with
the service `http://127.0.0.1:8787`, or the port written in Clak. This has not been tried yet.

Only this phone reaches the port, and what comes to it needs a token like the rest. The secrets
of a tunnel are kept encrypted, and the app says who can read what passes before the user turns
it on.

**Tailscale:** being in the user's tailnet isn't enough, because a hosted agent isn't in it: only
Funnel has a public address. Its relays can't decrypt the traffic, which ngrok and Cloudflare
can. It needs a platform with Tailscale's command line, so not its Android app; TailSocks, a
community app, says it has Funnel on Android, and would go with "A tunnel of yours". To be tried;
if it is good, a file of its own could follow.

### 2. Who is asking: agents

`Platform::agent_of` starts from a process id, and `AgentIdentity` is keyed by
`pid:started`. A remote client has no process here, so `AgentIdentity::remote` has pid 0, which
no agent's process has, and a number for each session. An enum with the two kinds would be
clearer, and touches every place that builds an identity: to be decided together.

- The HTTP server makes the identity from the verified token. Nothing in the request's body
  can choose it.
- Its session is alive until an hour after its last call, or until the user revokes it. The
  questions say so, instead of "when the agent exits".
- The sign-in counts as the permission to connect. Each program, and each command that isn't
  approved, still asks.
- **A limit to accept:** the conversations of a hosted agent share one sign-in, so "for this session" can't
  mean one conversation: it means that hour.

### 3. Who is answering: apps

As on the desktop, there are two ways, for two different needs.

#### MCP servers

An app that offers MCP must not have to know Clak: it is **the user who adds it in Clak**,
Programs, Add a server. There are two kinds, and `clak-connectors` runs both:

- **by its address**, on the internet, on the network, or in an app that listens on the phone;
- **inside an app** on the phone. Clak lists the apps that offer one, the app asks the user
  whether to let Clak in, and Clak binds to it: [MCP between Android apps](android-mcp.md). From
  there on it is a server over stdio: `ConnectorHub::add_app`, and the trait `Apps`, which
  Kotlin implements. Clak remembers the app by package **and** certificate, and being bound
  keeps it awake, or Android would freeze it in the background.

A server that wants an OAuth sign-in can't be added on the phone yet: only one with a token,
or with nothing.

#### Extensions

For an app that has no MCP, and gets a minimal integration made for Clak, as Blender has on the
desktop. It speaks [Clak's own protocol](protocol.md), and connects by itself.

On Linux, `attest_loopback` finds a program through `/proc/net/tcp`. Since Android 10 apps
can't read `/proc/net`
([privacy changes](https://developer.android.com/about/versions/10/privacy/changes)), and
an app can't read another app's files, so it can't read `daemon.json` either.

So there is a **bound service** instead of the port and the token (`ConnectService`).

1. The app binds to Clak's service.
2. Clak reads the caller with `Binder.getCallingUid()`, then its package and the SHA-256 of
   its signing certificate from `PackageManager`.
3. Clak returns one end of a socket pair. The current protocol runs on it, unchanged.

An app is remembered by package **and** certificate: an update keeps its permission, a
different app with the same name doesn't get it. UIDs shared by several packages are refused.

In `clak-hub`, `app_channel::serve` takes any stream and says where the origin comes from:
from the two ports, as before, or already attested. The desktop behaves as it did.

The app side is a small Kotlin library, `android/kit`: bind, register, offer commands, answer
calls. How to use it: [Connecting an Android app](android-apps.md).

**Awake.** Android freezes the apps that aren't in front, and a frozen app doesn't answer a
command. While an app is connected, Clak binds to a service of the library in that app, and
so lends it the priority of its own foreground service. An app can hold this only as long as it
keeps the connection's binder; one the user denied should lose it at once, and today it
is the library, not Clak, that lets go.

### 4. Questions

What the hub has to show waits in a queue (`clak-android`'s `Screen`) until Kotlin takes it: its
questions, and what the desktop's panel gets, the state and the log. So the app has the
desktop's tabs, Status, Programs, Log and Settings, in one window (`MainActivity`, `Pages`).

A question opens as a page of that window when Clak is on screen; otherwise there is a
notification, which opens it. **Deny** is also on the notification.

**Allow** is on the page and, since Android 12, on the notification of some questions: opening
Clak sends the app the command is for to the background, where some commands can't work (a
picture of its screen). From there it asks to unlock the phone, and it is the narrowest yes: **Allow
once** for a command, **Allow session** for an agent that wants to use a program. The expanded
notification shows the question, its warning and what the agent sends. The page remains the only
way when that doesn't fit, when a command is destructive or has changed since it was approved,
and for everything else: an agent or an app that connects, Clak's settings, a server's question.

Leaving the page isn't an answer: the question waits in
Status, and in its notification once the user leaves Clak, until the hub withdraws it after
120 seconds. Without permission to post notifications, the hub can ask only while Clak is
open, and says so.

The question has the same parts, order and words as on the desktop:
see [the design system](design-system.md).

### 5. Living in the background

The hub runs in a foreground service with a visible notification and a Stop button, until the
user stops it. If Android ends the process to make room, it starts the service again; if it
doesn't allow that, a notification says that the hub has stopped. Some makers' battery savers
end apps anyway: Clak can't prevent it, only be excluded from them in the phone's settings.
Since Android 14 the notification can be swiped away, and the hub keeps running.

**Updates.** A released Clak looks at the latest GitHub release every hour, while the hub runs or
Clak is open, and says when there is a newer one. It installs from Settings or, if the user turns
that on, by itself when no agent is connected, remote access is off and Clak isn't on screen.
The hub then starts again if it was running; remote access doesn't. Android asks the user once to
let Clak install apps, and checks that the update has the same key as the installed app. Since
Android 12 an app can update itself without another question, though the system may still ask.
Google Play doesn't allow an app to update itself like this: a version for it would do without.

Its type is `specialUse`, to be confirmed: `dataSync` is limited to
[6 hours in 24](https://developer.android.com/develop/background-work/services/fgs/timeout)
for apps that target Android 15; `specialUse` needs a justification on Google Play.

Remote access is **off by default**, turned on by the user, and off again after twelve hours,
or when the hub stops. While it is on, the notification says so.

### 6. Secrets

Tokens and keys go in a `FileBox` with a `BlobCipher`; its key is kept encrypted by one in the
Android Keystore.
Clak's data is excluded from Android's cloud backup.

## Security

Today the hub listens on loopback only, and that is a promise of the README. This proposal
adds a way in from the internet, so it is a separate crate (`clak-remote`) that only the
Android app uses: the desktop builds don't include it unless we decide so.

| Risk | Answer |
| --- | --- |
| Someone finds the tunnel's address | No tool without a token; the sign-in needs the user twice on the phone. They can still use up the tunnel's monthly requests |
| Someone tricks the user into signing them in | The question shows where the access goes, but another person's Claude has the same address as the user's: the number, and the ten minutes, are what stops that |
| A token is stolen | Short life, rotation, one tap to revoke; new apps and commands still ask |
| Text in a photo or a file misleads the agent | Permissions per app and per command; writes ask by default |
| An app pretends to be another | UID and signing certificate, read from the system |
| The tunnel's provider reads the traffic | Stated clearly in the app; see the open questions |
| A bypass is left on | No bypass for remote agents |
| A remote agent widens its own access | `settings` isn't offered to remote agents |

## Other apps' intents

An experiment, to find out what an agent can do with the apps that know nothing of MCP.

**Programs → Apps on this phone and their intents** lists the installed apps and, for each, the
intent filters in its manifest: Android has no list of them, but every app can open another's
manifest. **Programs → Add a server → This phone** gives the same to the agents, as a program like
the others, with its questions: `apps`, `intents`, `who_answers` and `start`.

- **An intent shows, it doesn't tell.** `start` opens another app's page; what is on it, only the
  user sees. With `wait` the agent gets what the app gives back, which few actions do (`PICK`).
- **Android doesn't let an app open another from the background**: when Clak isn't on screen, `start`
  leaves a notification to tap. If the user allows Clak to appear on top of other apps, it opens
  at once.
- Clak starts only pages open to every app, and never its own. It starts no service and sends no broadcast.
- It needs `QUERY_ALL_PACKAGES`, which Google Play allows to few apps.

## Where we are

On a phone, with the first prototype: the hub starts, the test app connects after the user's
yes, and its three commands run, the one that returns a picture included.

Remote access works in the tests, over real HTTP on loopback: discovery, sign-in, a command that
returns a picture, refresh, revocation. On a phone, through ngrok, Claude signed in and used the
test app from a conversation: it read the note, added a line, and got the picture back. The test app
is an MCP server that knows nothing of Clak, added in Programs.

To be tried: the hub and a connected app after some time with the screen off; what the
makers' battery savers do; Android stopping the process and starting it again; the tunnel when
the phone goes from Wi-Fi to mobile data, or sleeps.

Next: the agreement on the security section, and a try of the photo engine on a phone.

## Building the prototype

It needs JDK 21, the Android SDK with the NDK named in `android/app/build.gradle.kts`, and Rust's
two targets:

```bash
rustup target add aarch64-linux-android x86_64-linux-android
cd android && ./gradlew assembleDebug
```

`./gradlew :app:testDebugUnitTest` goes through the pages on a simulated phone, without the native
library, and leaves pictures of them in `android/app/build/pages`.

`.github/workflows/android.yml` does the same and keeps the APK as an artifact of the run.
It is signed with that run's own debug key: before installing a newer one, uninstall the
one on the phone. It doesn't update itself.

The [Release workflow](../.github/workflows/release.yml) builds the released app, a separate one
on the phone (`dev.clak.android`, without `.debug`), and adds `Clak_X.Y.Z_android.apk` to the
release. It needs a key, once and for good: the installed apps accept updates only from it, so
if it is lost everyone has to uninstall Clak and set it up again. To make it, with a password
of your own when it asks:

```bash
keytool -genkeypair -storetype PKCS12 -keystore clak.p12 -alias clak -keyalg RSA -keysize 4096 \
  -validity 20000 -dname CN=Clak
base64 < clak.p12 | tr -d '\n'
```

The second command's text goes in the secret `ANDROID_KEYSTORE` of the `release` environment, the
password in `ANDROID_KEYSTORE_PASSWORD`. Keep the file and the password somewhere safe too.
Without the secrets the release goes out without the Android app.

## Steps

Each one is a pull request of its own.

1. **Hub** (done): `app_channel::serve` on any attested stream. No change in behaviour.
2. **Agent** (done): the shim's messages in a module shared by the transports. No change in behaviour.
3. **Android prototype** (done): the hub in an app, the MCP servers,
   the questions, the panel, and a test app. Its commands are called from Clak's own screen,
   directly or as an agent would, with its questions, without internet.
4. **Remote access** (done): the remote identity, Streamable HTTP, OAuth, the tunnel.
5. **End to end** (done): an agent runs the test app's command through a tunnel.
6. **The photo editor**, as a separate project.

Steps 1 to 3 don't expose anything to the network. Step 4 should reach `main` only once we
agree on the security section.

## Open questions

1. Does remote access belong in Clak, or in a separate project that uses its crates?
2. If it does, should the desktop have it too?
3. Which tunnel should be the first choice? ngrok is the simplest without a domain; Cloudflare
   inside the app would mean carrying `cloudflared`, which is in Go.
4. Tauri for the Android app, to share `ui/`, or Kotlin with the hub as a library? The bound
   service and the notifications need Kotlin either way.
5. Google Play, or APK and F-Droid only? It decides the foreground service's type.
6. The oldest Android version to support. Android 10 is a natural minimum.
