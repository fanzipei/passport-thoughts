---
name: passport-study-cards
description: Turn a learning question into source-backed Passport flash study cards, or turn user feedback about those cards into a tested update to their prompts and format rules. Use for Passport deep research, slide-sized study cards, and changes to how those cards are generated.
---

[简体中文](SKILL.zh_CN.md) · **English**

# Passport Study Cards

Use [planner.txt](references/planner.txt) to diversify source queries and [composer.txt](references/composer.txt) to turn evidence into cards. The Android build bundles these files from this skill. Rebuild and install the app after changing either prompt.

For a new deck, identify the requested level and scope, collect relevant material with source URLs, and distinguish primary evidence from background explanations. Give each card a purpose, one takeaway, and a compact supporting example, contrast, or caveat. End with a retrieval question. Cite only sources actually collected and keep their identifiers stable.

Before returning a deck or changing generation rules, read [the output contract](references/card-contract.md). Plan the phone and Passport views together. Sources remain readable and tappable on the phone. Keep the Passport card short enough to read in a few seconds.

When the user identifies an issue in Passport card generation, treat that feedback as a request to improve this skill. Reproduce the issue with a short example. Update the appropriate plan, composer, validator, or layout. Put confirmed reusable guidance in the shared files, keep topic-specific corrections in the deck or a narrow fixture, and test the failure case and an unaffected card. Say what changed and what test demonstrated it. Describe layout changes accurately as device-verified or preview-only.

Select the model through the service configuration. Preserve the card contract and citations across models. Before changing how a provider is accepted, test that provider's JSON reply with a representative deck. The skill does not select or modify credentials.
