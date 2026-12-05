---
type: feat
scopes: [editor]
audience: user
issues: [1552]
title: The visual data contract editor edits titles, allowed values, patterns, lengths, null, unique items and closed objects.
---

The field panel edits a field's title; for a text field its allowed values (one per line), pattern
and minimum and maximum length; whether a text, number, yes/no or date field may be null; whether a
list's items must be unique; and whether an object rejects fields the contract does not name. The
example editor follows these rules as you type: allowed values are a choice, a field that may be
null has a null toggle, and Autofill keeps a unique list's items distinct. A pattern that is not a
regular expression is marked in the field panel, and a contract with one is refused naming the field
instead of with Java's exception.

The breaking-change warning now measures the contract against the last release, the one the next
release's number is measured against, by the same rule, so it covers every rule and agrees with the
release. Changes to fields added since the release no longer warn, a break stays listed after it is
saved until it is undone or released, and saving asks to confirm only the changes it adds. A change
the warning cannot be certain of is shown as "counted to be safe", and a renamed field shows as the
old name removed.
