// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect

import app.epistola.suite.common.ids.BatchKey
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DocumentKey
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.model.RequestStatus
import app.epistola.suite.generation.collect.commands.EmitGenerationResult
import app.epistola.suite.generation.collect.domain.Partition
import app.epistola.suite.generation.collect.domain.ResultStatus
import app.epistola.suite.mediator.execute
import tools.jackson.databind.node.JsonNodeFactory
import java.time.OffsetDateTime
import java.util.UUID

/** Emit a result into [partition] as a finished render does, without rendering. Returns its sequence. */
fun emitResult(tenant: TenantKey, partition: Int): Long = EmitGenerationResult(
    request = DocumentGenerationRequest(
        id = GenerationRequestKey.of(UUID.randomUUID()),
        batchId = BatchKey.of(UUID.randomUUID()),
        tenantKey = tenant,
        catalogKey = CatalogKey.DEFAULT,
        templateKey = TemplateKey.of("invoice"),
        variantKey = VariantKey.of("default"),
        versionKey = null,
        environmentKey = EnvironmentKey.of("production"),
        releaseVersion = null,
        data = JsonNodeFactory.instance.objectNode(),
        filename = "doc.pdf",
        correlationId = null,
        routingKey = generateSequence(0) { it + 1 }.map { "key-$it" }.first { Partition.partitionFor(it) == partition },
        documentKey = null,
        status = RequestStatus.IN_PROGRESS,
        claimedBy = "test-instance",
        claimedAt = OffsetDateTime.now(),
        errorMessage = null,
        createdAt = OffsetDateTime.now(),
        startedAt = OffsetDateTime.now(),
        completedAt = null,
        expiresAt = null,
    ),
    status = ResultStatus.COMPLETED,
    documentId = DocumentKey.of(UUID.randomUUID()),
    sizeBytes = 1L,
    contentType = "application/pdf",
    error = null,
    completedAt = OffsetDateTime.now(),
).execute().sequence
