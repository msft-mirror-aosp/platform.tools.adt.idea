/*
 * Copyright (C) 2026 The Android Open Source Project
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
package org.jetbrains.android.exportSignedPackage

import com.android.ide.common.signing.KeystoreHelper
import com.android.ide.common.signing.SigningKeyValidator
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.wizard.CommitStepException
import com.intellij.openapi.project.Project
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RunsInEdt
import java.io.File
import java.security.interfaces.RSAPublicKey
import org.jetbrains.android.util.AndroidBundle
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder

@RunsInEdt
class NewKeyFormTest {

  private val projectRule = ProjectRule()
  private val tempFolder = TemporaryFolder()

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(projectRule).around(EdtRule()).around(tempFolder)

  @Test
  fun defaultKeySizeIs4096WithExpectedOptions() {
    val keystoreFile = File(tempFolder.root, "default.jks")
    val form = createForm(keystoreFile)

    assertThat(form.keySize).isEqualTo(KeystoreHelper.DEFAULT_KEY_SIZE)
    assertThat(form.keySize).isEqualTo(4096)

    val items = (0 until form.keySizeCombo.itemCount).map { form.keySizeCombo.getItemAt(it) }
    assertThat(NewKeyForm.SUPPORTED_KEY_SIZES).contains(KeystoreHelper.DEFAULT_KEY_SIZE)
    assertThat(items).containsNoDuplicates()
    assertThat(items).containsExactlyElementsIn(NewKeyForm.SUPPORTED_KEY_SIZES).inOrder()
    assertThat(items).containsExactly(4096, 3072, 2048).inOrder()

    assertThat(NewKeyForm.formatKeySize(4096)).isEqualTo("4096 (Recommended)")
    assertThat(NewKeyForm.formatKeySize(3072)).isEqualTo("3072")
    assertThat(NewKeyForm.formatKeySize(2048)).isEqualTo("2048")
  }

  @Test
  fun createKeyDefaultsToRsa4096WithSha512() {
    val keystoreFile = File(tempFolder.root, "rsa4096.jks")
    val form = createForm(keystoreFile)
    form.init()
    form.setKeyFieldsForTesting("releaseKey", "keypass123", "Test Developer")

    form.createKey()

    val cert = form.certificate
    assertThat(cert).isNotNull()
    assertThat(cert!!.publicKey.algorithm).isEqualTo("RSA")
    assertThat((cert.publicKey as RSAPublicKey).modulus.bitLength()).isEqualTo(4096)
    assertThat(cert.sigAlgName).isEqualTo("SHA512withRSA")
    assertThat(SigningKeyValidator.validate(cert).isStrong).isTrue()

    // Confirm the key persisted on disk matches.
    val persisted = KeystoreHelper.getCertificateInfo(null, keystoreFile, "storepass123", "keypass123", "releaseKey")
    assertThat((persisted.certificate.publicKey as RSAPublicKey).modulus.bitLength()).isEqualTo(4096)
    assertThat(persisted.certificate.sigAlgName).isEqualTo("SHA512withRSA")
  }

  @Test
  fun createKeyWith3072CreatesRsa3072WithSha256() {
    val keystoreFile = File(tempFolder.root, "rsa3072.jks")
    val form = createForm(keystoreFile)
    form.init()
    form.setKeySize(3072)
    form.setKeyFieldsForTesting("key3072", "keypass123", "Test Developer")

    form.createKey()

    val cert = form.certificate!!
    assertThat((cert.publicKey as RSAPublicKey).modulus.bitLength()).isEqualTo(3072)
    assertThat(cert.sigAlgName).isEqualTo("SHA256withRSA")
    assertThat(SigningKeyValidator.validate(cert).isStrong).isTrue()
  }

  @Test
  fun createKeyWith2048CreatesRsa2048WithSha256() {
    val keystoreFile = File(tempFolder.root, "rsa2048.jks")
    val form = createForm(keystoreFile)
    form.init()
    form.setKeySize(2048)
    form.setKeyFieldsForTesting("key2048", "keypass123", "Test Developer")

    form.createKey()

    val cert = form.certificate!!
    assertThat((cert.publicKey as RSAPublicKey).modulus.bitLength()).isEqualTo(2048)
    assertThat(cert.sigAlgName).isEqualTo("SHA256withRSA")
    assertThat(SigningKeyValidator.validate(cert).isStrong).isTrue()
  }

  @Test
  fun createKeyInExistingKeystoreWithoutInitDefaultsTo4096() {
    // Simulates ChooseKeyDialog, which embeds NewKeyForm without calling init().
    val keystoreFile = File(tempFolder.root, "existing.jks")
    KeystoreHelper.createNewStore(null, keystoreFile, "storepass123", "keypass1", "existingKey", "CN=Existing", 25, 2048)

    val form = createForm(keystoreFile, existingAliases = listOf("existingKey"))
    assertThat(form.keySize).isEqualTo(4096)
    form.setKeyFieldsForTesting("secondKey", "keypass2", "Second Key")

    form.createKey()

    val cert = form.certificate!!
    assertThat((cert.publicKey as RSAPublicKey).modulus.bitLength()).isEqualTo(4096)
    assertThat(cert.sigAlgName).isEqualTo("SHA512withRSA")
    // Ensure the original key in the keystore is intact.
    val original = KeystoreHelper.getCertificateInfo(null, keystoreFile, "storepass123", "keypass1", "existingKey")
    assertThat((original.certificate.publicKey as RSAPublicKey).modulus.bitLength()).isEqualTo(2048)
  }

  @Test
  fun createKeyWithWrongStorePasswordThrowsCommitStepException() {
    val keystoreFile = File(tempFolder.root, "protected.jks")
    KeystoreHelper.createNewStore(null, keystoreFile, "correctpass", "keypass1", "existingKey", "CN=Existing", 25, 2048)

    val form = createForm(keystoreFile, storePassword = "wrongpass")
    form.setKeySize(2048)
    form.setKeyFieldsForTesting("secondKey", "keypass2", "Second Key")

    assertThrows(CommitStepException::class.java) { form.createKey() }
    assertThat(form.certificate).isNull()
    assertThat(form.privateKey).isNull()
    assertThat(form.keyStore).isNull()
  }

  @Test
  fun createKeyWithInvalidCountryCodeLengthThrowsCommitStepException() {
    val expectedMessage = AndroidBundle.message("android.export.package.invalid.country.code.error")
    assertThat(expectedMessage).isEqualTo("Country Code must be 2 characters")

    for ((index, invalidCountryCode) in listOf("1", " 1 ", "USA").withIndex()) {
      val keystoreFile = File(tempFolder.root, "invalid_$index.jks")
      val form = createForm(keystoreFile)
      form.setKeySize(2048)
      form.setKeyFieldsForTesting("key0", "keypass123", "Test Developer")
      form.setCountryCodeForTesting(invalidCountryCode)

      val error = assertThrows(CommitStepException::class.java) { form.createKey() }
      assertThat(error).hasMessageThat().isEqualTo(expectedMessage)
      assertThat(keystoreFile.exists()).isFalse()
      assertThat(form.certificate).isNull()
      assertThat(form.privateKey).isNull()
      assertThat(form.keyStore).isNull()
    }
  }

  @Test
  fun createKeyWithTwoCharCountryCodeSucceeds() {
    for (countryCode in listOf("US", " 11 ")) {
      val trimmed = countryCode.trim()
      val keystoreFile = File(tempFolder.root, "valid_$trimmed.jks")
      val form = createForm(keystoreFile)
      form.setKeySize(2048)
      form.setKeyFieldsForTesting("key0", "keypass123", "Test Developer")
      form.setCountryCodeForTesting(countryCode)

      form.createKey()

      val cert = form.certificate!!
      assertThat(cert.subjectX500Principal.name).contains("C=$trimmed")
      assertThat(keystoreFile.exists()).isTrue()
    }
  }

  @Test
  fun createKeyWithWhitespaceCountryCodeThrowsCommitStepException() {
    val expectedMessage = AndroidBundle.message("android.export.package.invalid.country.code.error")

    for ((index, whitespaceCountryCode) in listOf(" ", "  ", "   ", "\t").withIndex()) {
      val keystoreFile = File(tempFolder.root, "whitespace_$index.jks")
      val form = createForm(keystoreFile)
      form.setKeySize(2048)
      form.setKeyFieldsForTesting("key0", "keypass123", "Test Developer")
      form.setCountryCodeForTesting(whitespaceCountryCode)

      val error = assertThrows(CommitStepException::class.java) { form.createKey() }
      assertThat(error).hasMessageThat().isEqualTo(expectedMessage)
      assertThat(keystoreFile.exists()).isFalse()
      assertThat(form.certificate).isNull()
      assertThat(form.privateKey).isNull()
      assertThat(form.keyStore).isNull()
    }
  }

  @Test
  fun createKeyWithOnlyWhitespaceCountryCodeThrowsCertificateFieldError() {
    val expectedMessage = AndroidBundle.message("android.export.package.specify.certificate.field.error")
    val keystoreFile = File(tempFolder.root, "only_whitespace_country.jks")
    val form = createForm(keystoreFile)
    form.setKeySize(2048)
    form.setKeyFieldsForTesting("key0", "keypass123", "")
    form.setCountryCodeForTesting("  ")

    val error = assertThrows(CommitStepException::class.java) { form.createKey() }
    assertThat(error).hasMessageThat().isEqualTo(expectedMessage)
    assertThat(keystoreFile.exists()).isFalse()
    assertThat(form.certificate).isNull()
    assertThat(form.privateKey).isNull()
    assertThat(form.keyStore).isNull()
  }

  @Test
  fun createKeyWithEmptyCountryCodeSucceeds() {
    val keystoreFile = File(tempFolder.root, "empty_country.jks")
    val form = createForm(keystoreFile)
    form.setKeySize(2048)
    form.setKeyFieldsForTesting("key0", "keypass123", "Test Developer")
    form.setCountryCodeForTesting("")

    form.createKey()

    val cert = form.certificate!!
    assertThat(cert.subjectX500Principal.name).doesNotContain("C=")
    assertThat(keystoreFile.exists()).isTrue()
  }

  private fun createForm(
    keystoreFile: File,
    storePassword: String = "storepass123",
    existingAliases: List<String> = emptyList(),
  ): NewKeyForm {
    return object : NewKeyForm() {
      override fun getExistingKeyAliasList(): List<String> = existingAliases

      override fun getProject(): Project = projectRule.project

      override fun getKeyStorePassword(): CharArray = storePassword.toCharArray()

      override fun getKeyStoreLocation(): String = keystoreFile.absolutePath
    }
  }
}
