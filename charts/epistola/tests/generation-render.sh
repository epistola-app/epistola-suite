#!/usr/bin/env bash
# SPDX-FileCopyrightText: Epistola Nederland B.V.
#
# SPDX-License-Identifier: AGPL-3.0-only

set -euo pipefail

chart_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"

# Empty values keep the application defaults: nothing rendered.
defaults="$(helm template generation-test "${chart_dir}" --set encryption.enabled=false)"
for absent in EPISTOLA_GENERATION_FONTCACHE_MAXSIZE EPISTOLA_GENERATION_FONTCACHE_MAXFACES; do
  if grep -Fq "name: ${absent}" <<<"${defaults}"; then
    echo "Default render must not set ${absent}" >&2
    exit 1
  fi
done

configured="$(helm template generation-test "${chart_dir}" \
  --set encryption.enabled=false \
  --set generation.fontCache.maxSize=512MB \
  --set generation.fontCache.maxFaces=32)"
for pair in \
  'EPISTOLA_GENERATION_FONTCACHE_MAXSIZE|"512MB"' \
  'EPISTOLA_GENERATION_FONTCACHE_MAXFACES|"32"'; do
  name="${pair%%|*}"
  value="${pair#*|}"
  if ! grep -A1 -F "name: ${name}" <<<"${configured}" | grep -Fq "value: ${value}"; then
    echo "Expected ${name} to render as ${value}" >&2
    exit 1
  fi
done

# 0 turns the cache off, so it must render although it is falsy.
disabled="$(helm template generation-test "${chart_dir}" --set encryption.enabled=false --set generation.fontCache.maxFaces=0)"
if ! grep -A1 -F 'name: EPISTOLA_GENERATION_FONTCACHE_MAXFACES' <<<"${disabled}" | grep -Fq 'value: "0"'; then
  echo 'maxFaces=0 must render EPISTOLA_GENERATION_FONTCACHE_MAXFACES as "0"' >&2
  exit 1
fi

# The schema refuses values the application could not bind.
for bad in 'generation.fontCache.maxSize=lots' 'generation.fontCache.maxFaces=-1'; do
  if helm template generation-test "${chart_dir}" --set encryption.enabled=false --set "${bad}" >/dev/null 2>&1; then
    echo "Schema must refuse ${bad}" >&2
    exit 1
  fi
done

# Render limits and interactive generation: empty values keep the application defaults.
for absent in EPISTOLA_GENERATION_RENDERLIMITS_MAXELEMENTS EPISTOLA_GENERATION_RENDERLIMITS_GENERATIONTIMEOUT \
  EPISTOLA_GENERATION_RENDERLIMITS_PREVIEWTIMEOUT EPISTOLA_GENERATION_INTERACTIVE_PUBLICBASEURL \
  EPISTOLA_GENERATION_INTERACTIVE_DEFAULTEXPIRY EPISTOLA_GENERATION_INTERACTIVE_MAXEXPIRY \
  EPISTOLA_GENERATION_INTERACTIVE_LINKLIFETIME EPISTOLA_GENERATION_INTERACTIVE_SESSIONIDLETIMEOUT \
  EPISTOLA_GENERATION_INTERACTIVE_PREVIEWCONCURRENCY EPISTOLA_GENERATION_INTERACTIVE_MAXDATASIZE \
  EPISTOLA_GENERATION_INTERACTIVE_ALLOWEDORIGINS; do
  if grep -Fq "name: ${absent}" <<<"${defaults}"; then
    echo "Default render must not set ${absent}" >&2
    exit 1
  fi
done

budgeted="$(helm template generation-test "${chart_dir}" \
  --set encryption.enabled=false \
  --set generation.renderLimits.maxElements=50000 \
  --set generation.renderLimits.generationTimeout=30s \
  --set generation.renderLimits.previewTimeout=10s \
  --set generation.interactive.publicBaseUrl=https://suite.example.org \
  --set generation.interactive.defaultExpiry=48h \
  --set generation.interactive.maxExpiry=14d \
  --set generation.interactive.linkLifetime=10m \
  --set generation.interactive.sessionIdleTimeout=30m \
  --set generation.interactive.previewConcurrency=8 \
  --set generation.interactive.maxDataSize=2MB \
  --set 'generation.interactive.allowedOrigins={https://app.example.org,https://other.example.org}')"
for pair in \
  'EPISTOLA_GENERATION_RENDERLIMITS_MAXELEMENTS|"50000"' \
  'EPISTOLA_GENERATION_RENDERLIMITS_GENERATIONTIMEOUT|"30s"' \
  'EPISTOLA_GENERATION_RENDERLIMITS_PREVIEWTIMEOUT|"10s"' \
  'EPISTOLA_GENERATION_INTERACTIVE_PUBLICBASEURL|"https://suite.example.org"' \
  'EPISTOLA_GENERATION_INTERACTIVE_DEFAULTEXPIRY|"48h"' \
  'EPISTOLA_GENERATION_INTERACTIVE_MAXEXPIRY|"14d"' \
  'EPISTOLA_GENERATION_INTERACTIVE_LINKLIFETIME|"10m"' \
  'EPISTOLA_GENERATION_INTERACTIVE_SESSIONIDLETIMEOUT|"30m"' \
  'EPISTOLA_GENERATION_INTERACTIVE_PREVIEWCONCURRENCY|"8"' \
  'EPISTOLA_GENERATION_INTERACTIVE_MAXDATASIZE|"2MB"' \
  'EPISTOLA_GENERATION_INTERACTIVE_ALLOWEDORIGINS|"https://app.example.org,https://other.example.org"'; do
  name="${pair%%|*}"
  value="${pair#*|}"
  if ! grep -A1 -F "name: ${name}" <<<"${budgeted}" | grep -Fq "value: ${value}"; then
    echo "Expected ${name} to render as ${value}" >&2
    exit 1
  fi
done

for bad in 'generation.renderLimits.maxElements=0' 'generation.renderLimits.generationTimeout=soon' \
  'generation.interactive.publicBaseUrl=suite.example.org' 'generation.interactive.previewConcurrency=0' \
  'generation.interactive.maxDataSize=1000' \
  'generation.interactive.allowedOrigins={https://app.example.org/path}'; do
  if helm template generation-test "${chart_dir}" --set encryption.enabled=false --set "${bad}" >/dev/null 2>&1; then
    echo "Schema must refuse ${bad}" >&2
    exit 1
  fi
done

# Feature toggle defaults: nothing by default; false renders although it is falsy.
if grep -Fq 'name: EPISTOLA_FEATURES_' <<<"${defaults}"; then
  echo 'Default render must not set any EPISTOLA_FEATURES_ variable' >&2
  exit 1
fi
toggled="$(helm template generation-test "${chart_dir}" --set encryption.enabled=false \
  --set features.resourceRelocation=false --set features.aiChat=true)"
for pair in 'EPISTOLA_FEATURES_RESOURCERELOCATION|"false"' 'EPISTOLA_FEATURES_AICHAT|"true"'; do
  name="${pair%%|*}"
  value="${pair#*|}"
  if ! grep -A1 -F "name: ${name}" <<<"${toggled}" | grep -Fq "value: ${value}"; then
    echo "Expected ${name} to render as ${value}" >&2
    exit 1
  fi
done

# Interactive generation switched on for every tenant needs the address its form is served at.
if out="$(helm template generation-test "${chart_dir}" --set encryption.enabled=false \
  --set features.interactiveGeneration=true 2>&1)"; then
  echo 'features.interactiveGeneration=true without generation.interactive.publicBaseUrl must fail' >&2
  exit 1
fi
grep -Fq 'needs generation.interactive.publicBaseUrl' <<<"${out}" || { echo "Unexpected failure: ${out}" >&2; exit 1; }
served="$(helm template generation-test "${chart_dir}" --set encryption.enabled=false \
  --set features.interactiveGeneration=true --set generation.interactive.publicBaseUrl=https://suite.example.org)"
grep -A1 -F 'name: EPISTOLA_FEATURES_INTERACTIVEGENERATION' <<<"${served}" | grep -Fq 'value: "true"' \
  || { echo 'Expected EPISTOLA_FEATURES_INTERACTIVEGENERATION to render as "true"' >&2; exit 1; }
# Off needs no address.
helm template generation-test "${chart_dir}" --set encryption.enabled=false --set features.interactiveGeneration=false >/dev/null

if helm template generation-test "${chart_dir}" --set encryption.enabled=false --set features.aiChat=yes >/dev/null 2>&1; then
  echo 'Schema must refuse features.aiChat=yes' >&2
  exit 1
fi

echo "Generation rendering checks passed."
