# Training-material check

A release may change what the website's trainings show and ask: screenshots, lesson steps,
exercise checks, decks, and the Suite version the training stack runs. So every release, a
pre-release too, files an issue on the website for the trainings (`modules/trainings`) and
exercises (`modules/exercises`) to be checked against it.

The website's issues are on Forgejo (`epistola-product/website`), not GitHub:

```bash
tea issues create -r epistola-product/website \
  --title "Training material: check against Suite vX.Y.Z" \
  --description "$BODY"
```

`$BODY` links the GitHub Release and lists the release's user-facing entries (`**[user]**` and
untagged) as a checklist, each ticked off once the material is checked or changed for it. Leave out
`**[dev]**` entries. Give the user the issue's link.
