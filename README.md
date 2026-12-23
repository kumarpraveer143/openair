<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/openair-logo-dark.svg">
    <img src="docs/brand/openair-logo-light.svg" alt="OpenAir" width="380">
  </picture>
</p>

<p align="center">
  <b>Timidlly</b>: <a href="https://x.com/timidlly">X (Twitter)</a> · <a href="https://www.linkedin.com/company/timidlly/">LinkedIn</a>
  &nbsp;&nbsp;|&nbsp;&nbsp;
  <b>SomitraSR</b>: <a href="https://x.com/TheSomitraSR">X (Twitter)</a> · <a href="https://www.linkedin.com/in/thesomitrasr">LinkedIn</a>
</p>

# OpenAir by Timidlly

An assistant that works in your apps. Tell it what you want, and it looks at the screen, plans the steps and does them: taps, clicks, typing and scrolling. It floats over your apps, shows what it is doing, and **Stop** is always there.

It thinks with the AI you choose: Claude, Gemini, another service, or your own AI agent over MCP with no API key.

## Supported platforms

This is the real state of each one, as of December 23, 2026.

| Platform | Folder | State |
|---|---|---|
| **Android** 11 or newer | [`android/`](android) | Test version 0.13. Builds and runs on a phone. |
| **Linux** | [`desktop/`](desktop) | Runs from source. Tested with a scripted demo, not on real apps yet. |
| **Windows** | [`desktop/`](desktop) | Written, not built yet. |
| **Mac** | [`desktop/`](desktop) | Written, not built yet. Needs macOS 14 or newer. |

## Start here

- **Android:** [what it does, how to build and install it](android/README.md), and [how it works](android/docs/DESIGN.md)
- **Windows, Linux and Mac:** [how to try and build it](desktop/README.md), and [the guide](desktop/docs/GUIDE.md)
- **AI agents and anyone changing the code:** [AGENTS.md](AGENTS.md)

## Known problems

- **Android:** in calls the other person may not hear OpenAir. [Issue #1](https://github.com/thesomitrasr/openair/issues/1), to be fixed later.
- **Desktop:** no installer exists yet, and the Mac and Windows code has not been compiled since its redesign.

## Before you use it

OpenAir can see your screen and act in your apps. The **test** versions do risky steps without asking and ask only before they pay. Use the **production** versions for anything that matters: they also ask before they send, call, delete or install.

What a task needs from the screen goes to the AI service you chose. There is no OpenAir server and no tracking. Password fields are left out.

There are no keys in this repository. Never commit one.

## Licences

- `desktop/` is under the MIT License, see [desktop/LICENSE](desktop/LICENSE). It is built on [Freefall](https://github.com/walidboulanouar/freefall), and that notice has to stay.
- `android/` belongs to Timidlly, and no open source licence has been chosen for it. The parts that others wrote or inspired are in [android/THIRD_PARTY_NOTICES.txt](android/THIRD_PARTY_NOTICES.txt), and those notices have to stay.
- The OpenAir and Timidlly names and logos are not covered by any of these.
