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

## The idea

Phones and computers are full of apps, and each one makes you learn its buttons. OpenAir turns that around: you say what you want, and it finds the buttons.

- **It works where you are.** It floats over your apps and reads the screen that is open, so "send hi" with a chat open means that chat.
- **It works in apps that offer no connection to AI,** because it uses the screen the way a person does.
- **You choose the brain.** Use your own key for Claude, Gemini or another service, or let an AI agent that you already have do the thinking over MCP.
- **You can watch it and stop it.** The plan and every touch are shown, and **Stop** is always in the same place.
- **It remembers on your device.** Tasks, notes and conversations are kept there, not on a server of ours.

## What people can use it for

| Use | For example |
|---|---|
| **Hands are busy** | "Reply to Mom that I'm leaving now", while cooking or walking |
| **Long, dull steps** | Going through an app's settings, filling in a form, copying details from one app to another |
| **Finding things** | "Look in my mail for the train ticket and tell me the time" |
| **Hard to see or tap small buttons** | Speaking a task from start to end, with the answer read aloud |
| **Hindi and English, mixed** | Speaking the way you talk at home |
| **Messages while you're away** | Answering chats for you, always saying that it is an AI. Off until you switch it on. |
| **AI agents and developers** | Giving an agent such as Claude Code a real phone to work on, over MCP |

These are what it is made for. It is an early version, it can make mistakes, and not every one has been tried in every app. Calls have a known problem, see below.

## Supported platforms

This is the real state of each one, as of December 23, 2026.

| Platform | Folder | State |
|---|---|---|
| **Android** 11 or newer | [`android/`](android) | Version 0.13, an early version. The test app runs on a phone. [Download](#download). |
| **Linux** | [`desktop/`](desktop) | Runs from source. Tested with a scripted demo, not on real apps yet. |
| **Windows** | [`desktop/`](desktop) | Written, not built yet. |
| **Mac** | [`desktop/`](desktop) | Written, not built yet. Needs macOS 14 or newer. |

## Download

**[Download OpenAir for Android 0.13](https://github.com/thesomitrasr/openair/raw/main/android/download/openair-0.13.apk)** (Android 11 or newer). [How to install it](android/README.md#install-it).

- It asks before it sends, calls, deletes, installs or pays.
- It is an early version. The test app from the same code has been used on a phone, but **this file itself has not been opened on one yet.**
- It is signed with a temporary key. When a version with the permanent key comes, you have to remove this one first, and its data goes with it.
- To check the file, its SHA-256 is `31132e61c123c4fc7f1875d15302491bc078bf50f97c8f94748e942a1c8ae844`.

Windows, Linux and Mac have nothing to download yet. You can run the Linux one [from source](desktop/README.md).

## Start here

- **Android:** [what it does, how to build and install it](android/README.md), and [how it works](android/docs/DESIGN.md)
- **Windows, Linux and Mac:** [how to try and build it](desktop/README.md), and [the guide](desktop/docs/GUIDE.md)
- **AI agents and anyone changing the code:** [AGENTS.md](AGENTS.md)

## Known problems

- **Android:** in calls the other person may not hear OpenAir. [Issue #1](https://github.com/thesomitrasr/openair/issues/1), to be fixed later.
- **Desktop:** no installer exists yet, and the Mac and Windows code has not been compiled since its redesign.

## Others that do something similar

What is written here comes from each project's own page, read on December 23, 2026. They change quickly, so check their pages too.

| Name | What it is | How OpenAir differs |
|---|---|---|
| [Skydive](https://learn.chatgpt.com/docs/features/skydive) (OpenAI) | Controls a Mac or Windows computer by voice or text, and acts while you are still talking. For ChatGPT Pro, and Business with a Premium seat. | Is made for Android and Linux too, you choose the AI, and it needs no ChatGPT plan |
| [Gemini screen automation](https://support.google.com/pixelphone/answer/16940971) (Google) | A beta in the Gemini app that does tasks in selected apps, on selected Pixel, Samsung and Motorola phones and in five countries | Runs on Android 11 or newer, has no fixed list of apps, and you choose the AI |
| [Panda](https://github.com/Ayush0Chaudhary/blurr) | An Android agent that sees the screen, taps, swipes and types. Free for personal use, with a separate licence for business. | Also works with no API key, through your own agent over MCP |
| [Mobilerun](https://github.com/droidrun/mobilerun) (formerly Droidrun) | An open source framework to control Android phones and iPhones with code or AI agents, from a computer or in its cloud | An app on the phone itself, for people who don't write code |
| [mobile-use](https://github.com/minitap-ai/mobile-use) (Minitap) | An open source agent that runs on a computer and controls Android phones and iOS simulators | Needs no computer |
| [Open-AutoGLM](https://github.com/zai-org/Open-AutoGLM) (Z.ai) | An open source phone agent with its own model. It runs on a computer and controls the phone through a cable or Wi-Fi. | Needs no computer, and you choose the AI |
| [Call Screen](https://support.google.com/phoneapp/answer/9118387) (Google) | Answers a call on Pixel phones and asks who is calling and why | Is meant to hold the whole talk for you. This does not work well yet, see the known problems. |
| [Claude computer use](https://support.claude.com/en/articles/14128542-let-claude-use-your-computer) (Anthropic) | Lets Claude click, type and open apps on Mac and Windows, and asks before each app | Covers Android and Linux too, and other AI services |
| [Freefall](https://github.com/walidboulanouar/freefall) | An open source voice and screen agent for Mac, with Windows and Linux in preview | OpenAir's desktop app is built on it, and OpenAir adds Android |

Several of these are further along than OpenAir. Their names belong to their owners, and none of them is connected to OpenAir.

## What comes next

These are plans, with no dates promised.

1. **Calls that the other person can hear.** [Issue #1](https://github.com/thesomitrasr/openair/issues/1) comes first.
2. **Windows, Linux and Mac apps that you can install,** tested on real apps.
3. **A permanent signing key,** so that later Android versions install over each other for good.
4. **Trying it on more phones,** above all Android 13 and newer, where the touch lock works in a new way.
5. **Video calls:** OpenAir's own face, with a mouth that follows its voice, in more calling apps.
6. **Phone and computer together:** start a task on one and finish it on the other.
7. **More languages** beside English and Hindi.

## Before you use it

OpenAir can see your screen and act in your apps. The **test** versions do risky steps without asking and ask only before they pay. The **production** versions also ask before they send, call, delete or install, and the download above is one of these.

What a task needs from the screen goes to the AI service you chose. There is no OpenAir server and no tracking. Password fields are left out.

There are no keys in this repository. Never commit one.

## Licences

- `desktop/` is under the MIT License, see [desktop/LICENSE](desktop/LICENSE). It is built on [Freefall](https://github.com/walidboulanouar/freefall), and that notice has to stay.
- `android/` belongs to Timidlly, and no open source licence has been chosen for it. The parts that others wrote or inspired are in [android/THIRD_PARTY_NOTICES.txt](android/THIRD_PARTY_NOTICES.txt), and those notices have to stay.
- The OpenAir and Timidlly names and logos are not covered by any of these.
