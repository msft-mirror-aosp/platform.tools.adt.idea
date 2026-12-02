/*
 * Copyright (C) 2019 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.tools.idea.model

import com.android.ide.common.xml.XmlPrettyPrinter
import com.android.manifmerger.MergingReport
import com.google.common.collect.ImmutableList
import com.intellij.openapi.module.Module
import org.w3c.dom.Document

internal sealed class MergedManifestException(
  info: MergedManifestInfo?,
  message: String,
  cause: Throwable? = null,
) : RuntimeException(info?.errorMessage(message) ?: message, cause) {

  /**
   * The manifest merger's logging records if the merge completed but its result could not be turned into a valid [MergedManifestSnapshot],
   * or an empty list if the merge itself failed. Kept so that the merger's errors can still be reported to the user. Only the records,
   * which are plain values, are kept rather than the [MergedManifestInfo], so that this exception does not retain the merged DOM, the facet
   * or PSI for as long as it is referenced (e.g. by a cached [MergedManifestSnapshot]).
   */
  @Transient val loggingRecords: ImmutableList<MergingReport.Record> = info?.loggingRecords ?: ImmutableList.of()

  class MergingError(module: Module, cause: Throwable) :
    MergedManifestException(null, "Manifest merger encountered an error processing module ${module.name}", cause)

  class MissingAttribute(val element: String, val namespace: String?, val attribute: String, info: MergedManifestInfo) :
    MergedManifestException(info, "Element \"$element\" missing attribute \"${attribute.prependNamespace(namespace)}\"")

  class MissingElement(val element: String, info: MergedManifestInfo) : MergedManifestException(info, "Missing element \"$element\"")

  class ParsingError(cause: Throwable) : MergedManifestException(null, "Parsing document error", cause)

  class InfrastructureError(cause: Throwable) : MergedManifestException(null, "Unexpected error during manifest merging", cause)
}

private fun MergedManifestInfo.errorMessage(reason: String): String {
  return "Error parsing the merged manifest for module \"${facet.module.name}\": $reason\n${xmlDocument?.toXmlString()}"
}

private fun String.prependNamespace(namespace: String?) = if (namespace == null) this else "$namespace:this"

private fun Document.toXmlString() = XmlPrettyPrinter.prettyPrint(this, true)
