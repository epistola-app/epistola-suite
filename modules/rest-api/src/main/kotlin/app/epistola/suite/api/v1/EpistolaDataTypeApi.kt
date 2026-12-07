// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.api.DataTypesApi
import app.epistola.api.model.CreateDataTypeRequest
import app.epistola.api.model.DataTypeDto
import app.epistola.api.model.DataTypeListResponse
import app.epistola.api.model.DataTypeUsageListResponse
import app.epistola.api.model.UpdateDataTypeRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The data types API (contract ADR 0009): the suite holds data types in its catalogs, but does not
 * answer them over REST yet. The contract asks a server that does not implement an operation to
 * answer it `501 operation-not-implemented`, not leave the route unmapped.
 */
@RestController
@RequestMapping("/api")
class EpistolaDataTypeApi : DataTypesApi {

    override fun listDataTypes(tenantKey: String, registry: String, namespace: String, catalogKey: String, release: String, q: String?, tag: String?, page: Int, size: Int): ResponseEntity<DataTypeListResponse> = throw ApiOperationNotImplementedException("listDataTypes")

    override fun createDataType(tenantKey: String, registry: String, namespace: String, catalogKey: String, release: String, createDataTypeRequest: CreateDataTypeRequest): ResponseEntity<DataTypeDto> = throw ApiOperationNotImplementedException("createDataType")

    override fun getDataType(tenantKey: String, registry: String, namespace: String, catalogKey: String, release: String, dataTypeKey: String): ResponseEntity<DataTypeDto> = throw ApiOperationNotImplementedException("getDataType")

    override fun updateDataType(tenantKey: String, registry: String, namespace: String, catalogKey: String, release: String, dataTypeKey: String, updateDataTypeRequest: UpdateDataTypeRequest, ifMatch: String?): ResponseEntity<DataTypeDto> = throw ApiOperationNotImplementedException("updateDataType")

    override fun deleteDataType(tenantKey: String, registry: String, namespace: String, catalogKey: String, release: String, dataTypeKey: String): ResponseEntity<Unit> = throw ApiOperationNotImplementedException("deleteDataType")

    override fun markDataTypeReady(tenantKey: String, registry: String, namespace: String, catalogKey: String, release: String, dataTypeKey: String): ResponseEntity<DataTypeDto> = throw ApiOperationNotImplementedException("markDataTypeReady")

    override fun listDataTypeUsage(tenantKey: String, registry: String, namespace: String, catalogKey: String, release: String, dataTypeKey: String, page: Int, size: Int): ResponseEntity<DataTypeUsageListResponse> = throw ApiOperationNotImplementedException("listDataTypeUsage")
}
