/*
 * Copyright (C) 2017 The Android Open Source Project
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

import com.android.ide.common.signing.SigningKeyValidator
import com.android.testutils.MockitoThreadLocalsCleaner
import com.android.testutils.file.createInMemoryFileSystem
import com.android.testutils.file.recordExistingFile
import com.android.testutils.file.someRoot
import com.android.tools.idea.help.AndroidWebHelpProvider
import com.android.tools.idea.testing.IdeComponents
import com.google.common.truth.Truth
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.CredentialStore
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.PasswordSafeSettings
import com.intellij.credentialStore.ProviderType
import com.intellij.credentialStore.keePass.InMemoryCredentialStore
import com.intellij.facet.FacetManager
import com.intellij.facet.FacetManagerFactory
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.ide.passwordSafe.impl.TestPasswordSafeImpl
import com.intellij.ide.wizard.CommitStepCancelledException
import com.intellij.ide.wizard.CommitStepException
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.EmptyRunnable
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.testFramework.LightPlatformTestCase
import com.intellij.util.concurrency.SameThreadExecutor
import com.intellij.util.io.outputStream
import com.intellij.util.ui.UIUtil
import com.intellij.workspaceModel.ide.legacyBridge.ModuleBridge
import java.io.File
import java.math.BigInteger
import java.nio.file.FileSystem
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.jetbrains.android.exportSignedPackage.KeystoreStep.KEY_PASSWORD_KEY
import org.jetbrains.android.exportSignedPackage.KeystoreStep.KEY_STORE_PASSWORD_KEY
import org.jetbrains.android.exportSignedPackage.KeystoreStep.trySavePasswords
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.android.facet.AndroidFacetConfiguration
import org.junit.Assert
import org.junit.Assert.assertThrows
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

private const val KEY_ALIAS = "testkey"
private const val KEY_STORE_PASSWORD = "123456"
private const val KEY_PASSWORD = "qwerty"

class KeystoreStepTest : LightPlatformTestCase() {

  private lateinit var ideComponents: IdeComponents
  private lateinit var facets: MutableList<AndroidFacet>
  private lateinit var myAndroidFacet1: AndroidFacet
  private lateinit var myAndroidFacet2: AndroidFacet

  private val keystore: KeyStore = createKeyStore().apply { addKey() }
  private lateinit var testKeyStorePath: String
  private val fileSystem: FileSystem =
    createInMemoryFileSystem().apply {
      val keystorePath = someRoot.resolve("test/path/to/keystore").also { testKeyStorePath = it.toString() }.recordExistingFile()
      keystore.store(keystorePath.outputStream(), KEY_STORE_PASSWORD.toCharArray())
    }

  private val mockitoCleaner = MockitoThreadLocalsCleaner()

  override fun setUp() {
    super.setUp()
    ideComponents = IdeComponents(project, testRootDisposable)
    facets = ArrayList()
    myAndroidFacet1 = AndroidFacet(module, AndroidFacet.NAME, AndroidFacetConfiguration())
    myAndroidFacet2 = AndroidFacet(module, AndroidFacet.NAME, AndroidFacetConfiguration())
    mockitoCleaner.setup()
  }

  private fun createKeyStore(keyStorePassword: String = KEY_STORE_PASSWORD): KeyStore =
    KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, keyStorePassword.toCharArray()) }

  private fun KeyStore.addKey(alias: String = KEY_ALIAS, password: String = KEY_PASSWORD, rsaBits: Int = 2048) {
    val keyPairGenerator = KeyPairGenerator.getInstance("RSA")
    keyPairGenerator.initialize(rsaBits)
    val sigAlg = if (rsaBits > 3072) "SHA512withRSA" else "SHA256withRSA"
    addKeyPair(alias, password, keyPairGenerator.generateKeyPair(), sigAlg)
  }

  private fun KeyStore.addDsaKey(alias: String = KEY_ALIAS, password: String = KEY_PASSWORD, dsaBits: Int = 1024) {
    val keyPairGenerator = KeyPairGenerator.getInstance("DSA")
    keyPairGenerator.initialize(dsaBits)
    addKeyPair(alias, password, keyPairGenerator.generateKeyPair(), "SHA256withDSA")
  }

  private fun KeyStore.addEcKey(alias: String = KEY_ALIAS, password: String = KEY_PASSWORD, curveName: String = "secp256r1") {
    val keyPairGenerator = KeyPairGenerator.getInstance("EC", BouncyCastleProvider())
    keyPairGenerator.initialize(ECGenParameterSpec(curveName))
    addKeyPair(alias, password, keyPairGenerator.generateKeyPair(), "SHA256withECDSA")
  }

  private fun KeyStore.addKeyPair(alias: String, password: String, keyPair: KeyPair, signatureAlgorithm: String) {
    val bcProvider = BouncyCastleProvider()
    val issuer = X500Name("CN=Test")
    val serial = BigInteger.valueOf(1)
    val notBefore = Date()
    val notAfter = Date(notBefore.time + 365L * 24 * 60 * 60 * 1000)

    val certBuilder = JcaX509v3CertificateBuilder(issuer, serial, notBefore, notAfter, issuer, keyPair.public)
    val signer = JcaContentSignerBuilder(signatureAlgorithm).setProvider(bcProvider).build(keyPair.private)
    val certHolder = certBuilder.build(signer)
    val cert = JcaX509CertificateConverter().setProvider(bcProvider).getCertificate(certHolder)

    setKeyEntry(alias, keyPair.private, password.toCharArray(), arrayOf(cert))
  }

  override fun tearDown() {
    try {
      mockitoCleaner.cleanupAndTearDown()
    } finally {
      super.tearDown()
    }
  }

  fun testNextSucceeds() {
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.BUNDLE)

    val settings = GenerateSignedApkSettings.getInstance(wizard.project)
    settings.KEY_STORE_PATH = testKeyStorePath
    settings.KEY_ALIAS = KEY_ALIAS
    settings.REMEMBER_PASSWORDS = false
    ideComponents.replaceProjectService(GenerateSignedApkSettings::class.java, settings)

    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep.myFileSystem =
      createInMemoryFileSystem().apply {
        val keystorePath = someRoot.resolve(testKeyStorePath).recordExistingFile()
        keystore.store(keystorePath.outputStream(), KEY_STORE_PASSWORD.toCharArray())
      }
    keystoreStep.keyStorePasswordField.text = KEY_STORE_PASSWORD
    keystoreStep.keyPasswordField.text = KEY_PASSWORD
    keystoreStep.keyStorePathField.text = testKeyStorePath
    keystoreStep._init()
    keystoreStep.commitForNext()
  }

  fun testModuleDropDownEnabledByDefault() {
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.BUNDLE)
    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    assertEquals(true, keystoreStep.myModuleCombo.isEnabled)
  }

  fun testModuleDropDownDisabledWhenOnlyOneFacet() {
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.APK)
    facets.add(myAndroidFacet1)
    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep._init()
    assertEquals(false, keystoreStep.myModuleCombo.isEnabled)
  }

  fun testModuleDropDownOrder() {
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.APK)
    val unsortedModulesOrder = listOf("appB", "app1", "appD", "xappC", "appA")
    val moduleBridge = module as ModuleBridge
    val fakeModules = mutableListOf<Module>()
    unsortedModulesOrder.forEach { name ->
      val nModule =
        object : ModuleBridge by moduleBridge {
          override fun getName(): String = name

          override fun dispose() {}
        }
      Disposer.register(testRootDisposable, nModule)
      facets.add(FakeAndroidFacet(nModule))
      fakeModules.add(nModule)
    }
    // The fake modules above are not registered in the workspace model (the platform resolves module entities by module instance),
    // so the real FacetManagerFactory can't create a FacetManager for them. Return an empty mock FacetManager for them instead.
    val originalFacetManagerFactory = project.getService(FacetManagerFactory::class.java)
    val emptyFacetManager = mock(FacetManager::class.java)
    ideComponents.replaceProjectService(
      FacetManagerFactory::class.java,
      object : FacetManagerFactory {
        override fun getFacetManager(module: Module): FacetManager =
          if (module in fakeModules) emptyFacetManager else originalFacetManagerFactory.getFacetManager(module)
      },
    )
    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep._init()

    val expectedModulesOrder = listOf("app1", "appA", "appB", "appD", "xappC")
    val currentModulesOrder = (0 until keystoreStep.myModuleCombo.itemCount).map { keystoreStep.myModuleCombo.getItemAt(it).module.name }
    assertEquals(expectedModulesOrder, currentModulesOrder)
  }

  fun testUpdatesInvalidSelection() {
    // if the current selected facet is no longer in the list of facets, then it should be updated to the first one in the list
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.APK)
    facets.add(myAndroidFacet1)
    facets.add(myAndroidFacet2)
    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep._init()
    assertEquals(myAndroidFacet1, keystoreStep.myModuleCombo.selectedItem)

    // remove the selected facet
    keystoreStep.myFacets.removeAt(0)

    keystoreStep._init()
    assertEquals(myAndroidFacet2, keystoreStep.myModuleCombo.selectedItem)
  }

  fun testRememberPasswords() {
    val testExportKeyPath = "test"
    File(testExportKeyPath).mkdir()

    val settings = GenerateSignedApkSettings()
    settings.KEY_STORE_PATH = testKeyStorePath
    settings.KEY_ALIAS = KEY_ALIAS
    settings.REMEMBER_PASSWORDS = true

    ideComponents.replaceProjectService(GenerateSignedApkSettings::class.java, settings)

    val passwordSafeSettings = PasswordSafeSettings()
    passwordSafeSettings.providerType = ProviderType.MEMORY_ONLY
    val passwordSafe = TestPasswordSafeImpl(passwordSafeSettings)
    ideComponents.replaceApplicationService(PasswordSafe::class.java, passwordSafe)

    val wizard = mock(ExportSignedPackageWizard::class.java)
    whenever(wizard.project).thenReturn(project)
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.APK)

    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep.myFileSystem = fileSystem

    assertEquals(testKeyStorePath, keystoreStep.keyStorePathField.text)
    assertEquals(KEY_ALIAS, keystoreStep.keyAliasField.text)
    assertEquals(0, keystoreStep.keyStorePasswordField.password.size)
    assertEquals(0, keystoreStep.keyPasswordField.password.size)

    // Set passwords and commit.
    keystoreStep.keyStorePasswordField.text = KEY_STORE_PASSWORD
    keystoreStep.keyPasswordField.text = KEY_PASSWORD
    keystoreStep.commitForNext()

    // Assert that the passwords are persisted and a new form instance fields populated as necessary.
    val keystoreStep2 = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    assertEquals(testKeyStorePath, keystoreStep2.keyStorePathField.text)
    assertEquals(KEY_ALIAS, keystoreStep2.keyAliasField.text)
    assertEquals(KEY_STORE_PASSWORD, String(keystoreStep2.keyStorePasswordField.password))
    assertEquals(KEY_PASSWORD, String(keystoreStep2.keyPasswordField.password))
  }

  fun testCommitForNextSavesPasswordsOnBackgroundExecutor() {
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.APK)

    val queuedTasks = mutableListOf<Runnable>()
    val keystoreStep = KeystoreStep(wizard, facets, Executor { queuedTasks.add(it) })
    configureStepWithKeyStore(keystoreStep, keystore)
    // Discard any password-loading tasks queued during construction/_init().
    queuedTasks.clear()

    keystoreStep.commitForNext()

    // Password saving must be deferred to the background executor rather than running synchronously on the calling thread.
    Truth.assertThat(queuedTasks).hasSize(1)
    val beforeExecution = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    assertEquals(0, beforeExecution.keyStorePasswordField.password.size)
    assertEquals(0, beforeExecution.keyPasswordField.password.size)

    queuedTasks.single().run()

    val afterExecution = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    assertEquals(KEY_STORE_PASSWORD, String(afterExecution.keyStorePasswordField.password))
    assertEquals(KEY_PASSWORD, String(afterExecution.keyPasswordField.password))
  }

  fun testDefaultExecutorSerializesPasswordSafeOperations() {
    val firstSaveStarted = CountDownLatch(1)
    val allowFirstSaveToFinish = CountDownLatch(1)
    val activeCalls = AtomicInteger(0)
    val maxConcurrency = AtomicInteger(0)
    val events = mutableListOf<String>()
    val recordEvents = AtomicBoolean(false)

    val passwordSafeSettings = PasswordSafeSettings()
    passwordSafeSettings.providerType = ProviderType.MEMORY_ONLY
    val backingStore = InMemoryCredentialStore()
    val serializedStore =
      object : CredentialStore by backingStore {
        private val blockedFirstSet = AtomicBoolean(false)

        private fun recordConcurrency() {
          val current = activeCalls.incrementAndGet()
          maxConcurrency.accumulateAndGet(current, Math::max)
        }

        override fun set(attributes: CredentialAttributes, credentials: Credentials?) {
          recordConcurrency()
          try {
            if (recordEvents.get()) {
              synchronized(events) { events.add(if (credentials != null) "save" else "clear") }
            }
            if (blockedFirstSet.compareAndSet(false, true)) {
              firstSaveStarted.countDown()
              Truth.assertThat(allowFirstSaveToFinish.await(10, TimeUnit.SECONDS)).isTrue()
            }
            backingStore.set(attributes, credentials)
          } finally {
            activeCalls.decrementAndGet()
          }
        }

        override fun get(attributes: CredentialAttributes): Credentials? {
          recordConcurrency()
          try {
            if (recordEvents.get()) {
              synchronized(events) { events.add("load") }
            }
            return backingStore.get(attributes)
          } finally {
            activeCalls.decrementAndGet()
          }
        }
      }
    ideComponents.replaceApplicationService(PasswordSafe::class.java, TestPasswordSafeImpl(passwordSafeSettings, serializedStore))

    val settings = GenerateSignedApkSettings()
    settings.KEY_STORE_PATH = testKeyStorePath
    settings.KEY_ALIAS = KEY_ALIAS
    settings.REMEMBER_PASSWORDS = true
    ideComponents.replaceProjectService(GenerateSignedApkSettings::class.java, settings)

    val wizard = mock(ExportSignedPackageWizard::class.java)
    whenever(wizard.project).thenReturn(project)
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.APK)

    try {
      // Production 2-arg constructor uses the shared sequential PASSWORD_SAFE_EXECUTOR.
      val step1 = KeystoreStep(wizard, facets)
      awaitPasswordSafeExecutor()
      maxConcurrency.set(0)
      recordEvents.set(true)

      configureStepWithKeyStore(step1, keystore)
      // First commit saves passwords (remember=true) and blocks inside the first PasswordSafe.set().
      step1.commitForNext()
      Truth.assertThat(firstSaveStarted.await(10, TimeUnit.SECONDS)).isTrue()

      // Simulate navigating Back -> unchecking "Remember passwords" -> Next while the first save is
      // still in flight, then reopening the wizard to load saved passwords.
      settings.REMEMBER_PASSWORDS = false
      val step2 = KeystoreStep(wizard, facets)
      configureStepWithKeyStore(step2, keystore)
      step2.commitForNext()

      settings.REMEMBER_PASSWORDS = true
      val reloadedStep = KeystoreStep(wizard, facets)

      allowFirstSaveToFinish.countDown()
      awaitPasswordSafeExecutor()
      UIUtil.dispatchAllInvocationEvents()

      Truth.assertThat(maxConcurrency.get()).isEqualTo(1)
      // FIFO order: step1 saves (2 saves + 4 deprecated clears), then step2 clears (6 clears), then reloadedStep loads.
      Truth.assertThat(events.indexOfLast { it == "save" }).isLessThan(events.indexOfFirst { it == "load" })
      Truth.assertThat(events.count { it == "save" }).isEqualTo(2)
      Truth.assertThat(events.count { it == "clear" }).isEqualTo(10)
      assertEquals(0, reloadedStep.keyStorePasswordField.password.size)
      assertEquals(0, reloadedStep.keyPasswordField.password.size)
    } finally {
      allowFirstSaveToFinish.countDown()
      awaitPasswordSafeExecutor()
    }
  }

  fun testTrySavePasswordsRethrowsCancellationExceptions() {
    val exceptions =
      listOf(
        ProcessCanceledException(),
        AlreadyDisposedException("disposed"),
        CancellationException("cancelled"),
      )
    for (exception in exceptions) {
      val passwordSafeSettings = PasswordSafeSettings()
      passwordSafeSettings.providerType = ProviderType.MEMORY_ONLY
      val throwingStore =
        object : CredentialStore {
          override fun get(attributes: CredentialAttributes): Credentials? = null

          override fun set(attributes: CredentialAttributes, credentials: Credentials?) {
            throw exception
          }
        }
      ideComponents.replaceApplicationService(PasswordSafe::class.java, TestPasswordSafeImpl(passwordSafeSettings, throwingStore))

      val thrown =
        Assert.assertThrows(exception::class.java) {
          trySavePasswords(testKeyStorePath, KEY_STORE_PASSWORD.toCharArray(), KEY_ALIAS, KEY_PASSWORD.toCharArray(), true)
        }
      Truth.assertThat(thrown).isSameAs(exception)
    }
  }

  fun testRemembersPasswordForAllKeystoresAndAliases() {
    val testKeyAlias1 = "testkey1"
    val testKeyAlias2 = "testkey2"
    val testKeyStorePath1 = fileSystem.someRoot.resolve("test/path/to/keystore1")
    val testKeyStorePath2 = fileSystem.someRoot.resolve("test/path/to/keystore2")
    val testKeyStoreLocation1 = testKeyStorePath1.toString()
    val testKeyStoreLocation2 = testKeyStorePath2.toString()

    // Setup in-memory PasswordSafe for tests
    val passwordSafeSettings = PasswordSafeSettings()
    passwordSafeSettings.providerType = ProviderType.MEMORY_ONLY
    val passwordSafe = TestPasswordSafeImpl(passwordSafeSettings)
    ideComponents.replaceApplicationService(PasswordSafe::class.java, passwordSafe)

    val wizard = mock(ExportSignedPackageWizard::class.java)
    whenever(wizard.project).thenReturn(project)
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.APK)

    val settings = GenerateSignedApkSettings()
    settings.KEY_ALIAS = testKeyAlias1
    settings.KEY_STORE_PATH = testKeyStoreLocation1
    settings.REMEMBER_PASSWORDS = true
    ideComponents.replaceProjectService(GenerateSignedApkSettings::class.java, settings)

    val keyStore1 =
      createKeyStore("keystore1").apply {
        addKey(testKeyAlias1, "keystore1_alias1")
        addKey(testKeyAlias2, "keystore1_alias2")
      }
    val keyStore2 =
      createKeyStore("keystore2").apply {
        addKey(testKeyAlias1, "keystore2_alias1")
        addKey(testKeyAlias2, "keystore2_alias2")
      }

    fileSystem.someRoot.resolve(testKeyStoreLocation1).recordExistingFile().also {
      keyStore1.store(it.outputStream(), "keystore1".toCharArray())
    }
    fileSystem.someRoot.resolve(testKeyStoreLocation2).recordExistingFile().also {
      keyStore2.store(it.outputStream(), "keystore2".toCharArray())
    }

    fun KeystoreStep.setFieldsAndCommit(keyStore: String, keyAlias: String, keyStorePassword: String, keyPassword: String) {
      keyStorePathField.text = keyStore
      keyAliasField.text = keyAlias
      keyStorePasswordField.text = keyStorePassword
      keyPasswordField.text = keyPassword
      commitForNext()
    }
    KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
      .apply { myFileSystem = fileSystem }
      .setFieldsAndCommit(
        keyStore = testKeyStoreLocation1,
        keyAlias = testKeyAlias1,
        keyStorePassword = "keystore1",
        keyPassword = "keystore1_alias1",
      )

    KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
      .apply { myFileSystem = fileSystem }
      .setFieldsAndCommit(
        keyStore = testKeyStoreLocation1,
        keyAlias = testKeyAlias2,
        keyStorePassword = "keystore1",
        keyPassword = "keystore1_alias2",
      )

    KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
      .apply { myFileSystem = fileSystem }
      .setFieldsAndCommit(
        keyStore = testKeyStoreLocation2,
        keyAlias = testKeyAlias1,
        keyStorePassword = "keystore2",
        keyPassword = "keystore2_alias1",
      )

    fun KeystoreStep.checkFields(keyStore: String, keyAlias: String, keyStorePassword: String, keyPassword: String) {
      assertEquals(keyStore, keyStorePathField.text)
      assertEquals(keyAlias, keyAliasField.text)
      assertEquals(keyStorePassword, String(keyStorePasswordField.password))
      assertEquals(keyPassword, String(keyPasswordField.password))
    }
    // Change settings back to first keystore and first alias
    settings.KEY_STORE_PATH = testKeyStoreLocation1
    settings.KEY_ALIAS = testKeyAlias1

    KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
      .checkFields(
        keyStore = testKeyStoreLocation1,
        keyAlias = testKeyAlias1,
        keyStorePassword = "keystore1",
        keyPassword = "keystore1_alias1",
      )

    // Change settings back to first keystore and second alias
    settings.KEY_STORE_PATH = testKeyStoreLocation1
    settings.KEY_ALIAS = testKeyAlias2

    KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
      .checkFields(
        keyStore = testKeyStoreLocation1,
        keyAlias = testKeyAlias2,
        keyStorePassword = "keystore1",
        keyPassword = "keystore1_alias2",
      )

    // Change settings back to second keystore
    settings.KEY_STORE_PATH = testKeyStoreLocation2
    settings.KEY_ALIAS = testKeyAlias1

    KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
      .apply { myFileSystem = fileSystem }
      .checkFields(
        keyStore = testKeyStoreLocation2,
        keyAlias = testKeyAlias1,
        keyStorePassword = "keystore2",
        keyPassword = "keystore2_alias1",
      )
  }

  // See b/64995008 & b/70937387 - we want to ensure smooth transition so that the user didn't have to retype both passwords
  fun testRememberPasswordsUsingLegacyRequestor() {
    val testLegacyKeyPassword = "somestuff"
    val legacyRequestor = KeystoreStep::class.java

    val settings = GenerateSignedApkSettings()
    settings.KEY_STORE_PATH = testKeyStorePath
    settings.KEY_ALIAS = KEY_ALIAS
    settings.REMEMBER_PASSWORDS = true

    ideComponents.replaceProjectService(GenerateSignedApkSettings::class.java, settings)

    val passwordSafeSettings = PasswordSafeSettings()
    passwordSafeSettings.providerType = ProviderType.MEMORY_ONLY
    val passwordSafe = TestPasswordSafeImpl(passwordSafeSettings)
    val keyPasswordKey = KeystoreStep.makePasswordKey(KEY_PASSWORD_KEY, settings.KEY_STORE_PATH, settings.KEY_ALIAS)
    passwordSafe.setPassword(CredentialAttributes(legacyRequestor.name, keyPasswordKey), testLegacyKeyPassword)
    ideComponents.replaceApplicationService(PasswordSafe::class.java, passwordSafe)

    val wizard = mock(ExportSignedPackageWizard::class.java)
    whenever(wizard.project).thenReturn(project)
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.APK)

    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep.myFileSystem = fileSystem
    assertEquals(testKeyStorePath, keystoreStep.keyStorePathField.text)
    assertEquals(KEY_ALIAS, keystoreStep.keyAliasField.text)
    // Yes, it's weird but before the fix for b/64995008 this was exactly the observed behavior: the keystore password would
    // never be populated, whereas the key password would be saved as expected.
    assertEquals(0, keystoreStep.keyStorePasswordField.password.size)
    assertEquals(testLegacyKeyPassword, String(keystoreStep.keyPasswordField.password))

    // Set passwords and commit.
    keystoreStep.keyStorePasswordField.text = KEY_STORE_PASSWORD
    keystoreStep.keyPasswordField.text = KEY_PASSWORD
    keystoreStep.commitForNext()

    // Now check that the old-style password is erased
    assertEquals(null, passwordSafe.getPassword(CredentialAttributes(legacyRequestor.name, keyPasswordKey)))
  }

  // See b/192344567. We had to replace requestor with service name once again
  // (change to the new API and use separate service name per keystore/alias).
  fun testRememberPasswordsUsingLegacyRequestor2() {
    val testLegacyKeyStorePassword = "111111"
    val testLegacyKeyPassword = "somestuff"
    val legacyKeystoreRequestor = "${KeystoreStep::class.java.name}\$KeyStorePasswordRequestor"
    val legacyKeyRequestor = "${KeystoreStep::class.java.name}\$KeyPasswordRequestor"
    val testExportKeyPath = "test"
    File(testExportKeyPath).mkdir()

    val settings = GenerateSignedApkSettings()
    settings.KEY_STORE_PATH = testKeyStorePath
    settings.KEY_ALIAS = KEY_ALIAS
    settings.REMEMBER_PASSWORDS = true

    ideComponents.replaceProjectService(GenerateSignedApkSettings::class.java, settings)

    val passwordSafeSettings = PasswordSafeSettings()
    passwordSafeSettings.providerType = ProviderType.MEMORY_ONLY
    val passwordSafe = TestPasswordSafeImpl(passwordSafeSettings)
    val keyStorePasswordKey = KeystoreStep.makePasswordKey(KEY_STORE_PASSWORD_KEY, settings.KEY_STORE_PATH, null)
    passwordSafe.setPassword(CredentialAttributes(legacyKeystoreRequestor, keyStorePasswordKey), testLegacyKeyStorePassword)
    val keyPasswordKey = KeystoreStep.makePasswordKey(KEY_PASSWORD_KEY, settings.KEY_STORE_PATH, settings.KEY_ALIAS)
    passwordSafe.setPassword(CredentialAttributes(legacyKeyRequestor, keyPasswordKey), testLegacyKeyPassword)
    ideComponents.replaceApplicationService(PasswordSafe::class.java, passwordSafe)

    val wizard = mock(ExportSignedPackageWizard::class.java)
    whenever(wizard.project).thenReturn(project)
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.APK)

    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep.myFileSystem = fileSystem
    assertEquals(testKeyStorePath, keystoreStep.keyStorePathField.text)
    assertEquals(KEY_ALIAS, keystoreStep.keyAliasField.text)
    assertEquals(testLegacyKeyStorePassword, String(keystoreStep.keyStorePasswordField.password))
    assertEquals(testLegacyKeyPassword, String(keystoreStep.keyPasswordField.password))

    // Set passwords and commit.
    keystoreStep.keyStorePasswordField.text = KEY_STORE_PASSWORD
    keystoreStep.keyPasswordField.text = KEY_PASSWORD
    keystoreStep.commitForNext()

    // Now check that the old-style password is erased.
    assertEquals(null, passwordSafe.getPassword(CredentialAttributes(legacyKeyRequestor, keyPasswordKey)))
    assertEquals(null, passwordSafe.getPassword(CredentialAttributes(legacyKeystoreRequestor, keyStorePasswordKey)))
  }

  fun testPasswordsReloadOnKeyStoreChange() {
    val testKeyStorePath1 = fileSystem.someRoot.resolve("test/path/to/keystore1").toString()
    val testKeyStorePassword1 = "keystorePassword1"
    val testKeyAlias1 = "testkey1"
    val testKeyPassword1 = "keyPassword1"
    val testKeyStorePath2 = fileSystem.someRoot.resolve("test/path/to/keystore2").toString()
    val testKeyStorePassword2 = "keystorePassword2"
    val testKeyAlias2 = "testkey2"
    val testKeyPassword2 = "keyPassword2"

    // Setup in-memory PasswordSafe for tests
    val passwordSafeSettings = PasswordSafeSettings()
    passwordSafeSettings.providerType = ProviderType.MEMORY_ONLY
    val passwordSafe = TestPasswordSafeImpl(passwordSafeSettings)
    ideComponents.replaceApplicationService(PasswordSafe::class.java, passwordSafe)

    val settings = GenerateSignedApkSettings()
    settings.KEY_ALIAS = testKeyAlias1
    settings.KEY_STORE_PATH = testKeyStorePath1
    settings.REMEMBER_PASSWORDS = true
    ideComponents.replaceProjectService(GenerateSignedApkSettings::class.java, settings)

    val wizard = mock(ExportSignedPackageWizard::class.java)
    whenever(wizard.project).thenReturn(project)
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.APK)

    trySavePasswords(testKeyStorePath1, testKeyStorePassword1.toCharArray(), testKeyAlias1, testKeyPassword1.toCharArray(), true)
    trySavePasswords(testKeyStorePath2, testKeyStorePassword2.toCharArray(), testKeyAlias2, testKeyPassword2.toCharArray(), true)

    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep._init()

    assertEquals(testKeyStorePassword1, String(keystoreStep.keyStorePasswordField.password))
    assertEquals(testKeyPassword1, String(keystoreStep.keyPasswordField.password))

    // Change keystore.
    keystoreStep.keyStorePathField.apply {
      text = testKeyStorePath2
      postActionEvent()
    }

    assertEquals(testKeyStorePassword2, String(keystoreStep.keyStorePasswordField.password))
    assertEmpty(String(keystoreStep.keyPasswordField.password))

    // Change key alias.
    keystoreStep.keyAliasField.textField.apply {
      text = testKeyAlias2
      postActionEvent()
    }

    assertEquals(testKeyStorePassword2, String(keystoreStep.keyStorePasswordField.password))
    assertEquals(testKeyPassword2, String(keystoreStep.keyPasswordField.password))
  }

  fun testGetHelpId() {
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.BUNDLE)
    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep._init()
    Truth.assertThat(keystoreStep.helpId).startsWith(AndroidWebHelpProvider.HELP_PREFIX + "studio/publish/app-signing")
  }

  fun testCommitWithIncorrectKeystorePasswordThrowsCommitStepException() {
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.BUNDLE)

    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep.myFileSystem = fileSystem
    keystoreStep.keyStorePasswordField.text = "wrong_password"
    keystoreStep.keyPasswordField.text = KEY_PASSWORD
    keystoreStep.keyStorePathField.text = testKeyStorePath
    keystoreStep.keyAliasField.text = KEY_ALIAS
    keystoreStep._init()
    assertThrows(CommitStepException::class.java) {
      keystoreStep.commitForNext()
    }
  }

  fun testCommitWithIncorrectKeyPasswordThrowsCommitStepException() {
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.BUNDLE)

    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep.myFileSystem = fileSystem
    keystoreStep.keyStorePasswordField.text = KEY_STORE_PASSWORD
    keystoreStep.keyPasswordField.text = "wrong_key_password"
    keystoreStep.keyStorePathField.text = testKeyStorePath
    keystoreStep.keyAliasField.text = KEY_ALIAS
    keystoreStep._init()
    assertThrows(CommitStepException::class.java) {
      keystoreStep.commitForNext()
    }
  }

  fun testCommitWithNonExistentKeystoreFileThrowsCommitStepException() {
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.BUNDLE)

    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep.myFileSystem = fileSystem
    keystoreStep.keyStorePasswordField.text = KEY_STORE_PASSWORD
    keystoreStep.keyPasswordField.text = KEY_PASSWORD
    keystoreStep.keyStorePathField.text = fileSystem.someRoot.resolve("non/existent/keystore").toString()
    keystoreStep.keyAliasField.text = KEY_ALIAS
    keystoreStep._init()
    assertThrows(CommitStepException::class.java) {
      keystoreStep.commitForNext()
    }
  }

  fun testCommitWithUnknownKeyAliasThrowsCommitStepException() {
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.BUNDLE)

    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep.myFileSystem = fileSystem
    keystoreStep.keyStorePasswordField.text = KEY_STORE_PASSWORD
    keystoreStep.keyPasswordField.text = KEY_PASSWORD
    keystoreStep.keyStorePathField.text = testKeyStorePath
    keystoreStep.keyAliasField.text = "unknown_alias"
    keystoreStep._init()
    assertThrows(CommitStepException::class.java) {
      keystoreStep.commitForNext()
    }
  }

  fun testNextSucceedsWithSpaceInKeystorePath() {
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.BUNDLE)

    val spaceKeyStorePath = fileSystem.someRoot.resolve("test/path with spaces/to/my keystore.jks").toString()
    val settings = GenerateSignedApkSettings.getInstance(wizard.project)
    settings.KEY_STORE_PATH = spaceKeyStorePath
    settings.KEY_ALIAS = KEY_ALIAS
    settings.REMEMBER_PASSWORDS = true

    val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    keystoreStep.myFileSystem =
      createInMemoryFileSystem().apply {
        val keystorePath = someRoot.resolve(spaceKeyStorePath).recordExistingFile()
        keystore.store(keystorePath.outputStream(), KEY_STORE_PASSWORD.toCharArray())
      }
    keystoreStep.keyStorePasswordField.text = KEY_STORE_PASSWORD
    keystoreStep.keyPasswordField.text = KEY_PASSWORD
    keystoreStep.keyStorePathField.text = spaceKeyStorePath
    keystoreStep._init()
    keystoreStep.commitForNext()

    // Reload in a fresh step to confirm saved passwords work when the keystore path has spaces.
    val reloadedStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
    assertEquals(spaceKeyStorePath, reloadedStep.keyStorePathField.text)
    assertEquals(KEY_ALIAS, reloadedStep.keyAliasField.text)
    assertEquals(KEY_STORE_PASSWORD, String(reloadedStep.keyStorePasswordField.password))
    assertEquals(KEY_PASSWORD, String(reloadedStep.keyPasswordField.password))
  }

  fun testLoadExistingKeysWithSpaceInKeystorePath() {
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.APK)

    val tempDir = Files.createTempDirectory("keystore dir with spaces")
    try {
      val keystoreFile = tempDir.resolve("my keystore.jks")
      Files.newOutputStream(keystoreFile).use { keystore.store(it, KEY_STORE_PASSWORD.toCharArray()) }

      val keystoreStep = KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE)
      keystoreStep.keyStorePathField.text = keystoreFile.toString()
      keystoreStep.keyStorePasswordField.text = KEY_STORE_PASSWORD

      val keys = ExportSignedPackageUtil.loadExistingKeys(keystoreStep)
      Truth.assertThat(keys).containsExactly(KEY_ALIAS)
    } finally {
      tempDir.toFile().deleteRecursively()
    }
  }

  fun testWeakRsa1024KeyTriggersWarningAndContinueAdvances() {
    val weakKeyStore = createKeyStore().apply { addKey(rsaBits = 1024) }
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.BUNDLE)

    val observedWarnings = mutableListOf<SigningKeyValidator.ValidationResult>()
    val keystoreStep =
      object : KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE) {
        override fun confirmWeakSigningKey(result: SigningKeyValidator.ValidationResult): Boolean {
          observedWarnings.add(result)
          return true
        }
      }
    configureStepWithKeyStore(keystoreStep, weakKeyStore)

    keystoreStep.commitForNext()

    Truth.assertThat(observedWarnings).hasSize(1)
    Truth.assertThat(observedWarnings.single().isWeak).isTrue()
    Truth.assertThat(observedWarnings.single().algorithm).isEqualTo("RSA")
    Truth.assertThat(observedWarnings.single().keySizeBits).isEqualTo(1024)
    verify(wizard).setCertificate(any())
    verify(wizard).setPrivateKey(any())
    verify(wizard).setGradleSigningInfo(any())
  }

  fun testWeakRsa1024KeyCancelPreventsAdvancingWithoutSettingSigningInfo() {
    val weakKeyStore = createKeyStore().apply { addKey(rsaBits = 1024) }
    val wizard = setupWizardHelper()
    whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.BUNDLE)

    val observedWarnings = mutableListOf<SigningKeyValidator.ValidationResult>()
    val keystoreStep =
      object : KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE) {
        override fun confirmWeakSigningKey(result: SigningKeyValidator.ValidationResult): Boolean {
          observedWarnings.add(result)
          return false
        }
      }
    configureStepWithKeyStore(keystoreStep, weakKeyStore)

    assertThrows(CommitStepCancelledException::class.java) { keystoreStep.commitForNext() }

    Truth.assertThat(observedWarnings).hasSize(1)
    Truth.assertThat(observedWarnings.single().algorithm).isEqualTo("RSA")
    Truth.assertThat(observedWarnings.single().keySizeBits).isEqualTo(1024)
    verify(wizard, never()).setCertificate(any())
    verify(wizard, never()).setPrivateKey(any())
    verify(wizard, never()).setGradleSigningInfo(any())
  }

  fun testWeakDsa1024KeyTriggersWarningForCancelAndContinue() {
    val dsaKeyStore = createKeyStore().apply { addDsaKey(dsaBits = 1024) }

    // Cancel path
    val cancelWizard = setupWizardHelper()
    whenever(cancelWizard.targetType).thenReturn(ExportSignedPackageWizard.APK)
    val cancelWarnings = mutableListOf<SigningKeyValidator.ValidationResult>()
    val cancelStep =
      object : KeystoreStep(cancelWizard, facets, SameThreadExecutor.INSTANCE) {
        override fun confirmWeakSigningKey(result: SigningKeyValidator.ValidationResult): Boolean {
          cancelWarnings.add(result)
          return false
        }
      }
    configureStepWithKeyStore(cancelStep, dsaKeyStore)

    assertThrows(CommitStepCancelledException::class.java) { cancelStep.commitForNext() }
    Truth.assertThat(cancelWarnings).hasSize(1)
    Truth.assertThat(cancelWarnings.single().algorithm).isEqualTo("DSA")
    Truth.assertThat(cancelWarnings.single().keySizeBits).isEqualTo(1024)
    verify(cancelWizard, never()).setCertificate(any())

    // Continue path
    val continueWizard = setupWizardHelper()
    whenever(continueWizard.targetType).thenReturn(ExportSignedPackageWizard.APK)
    val continueWarnings = mutableListOf<SigningKeyValidator.ValidationResult>()
    val continueStep =
      object : KeystoreStep(continueWizard, facets, SameThreadExecutor.INSTANCE) {
        override fun confirmWeakSigningKey(result: SigningKeyValidator.ValidationResult): Boolean {
          continueWarnings.add(result)
          return true
        }
      }
    configureStepWithKeyStore(continueStep, dsaKeyStore)

    continueStep.commitForNext()
    Truth.assertThat(continueWarnings).hasSize(1)
    Truth.assertThat(continueWarnings.single().algorithm).isEqualTo("DSA")
    verify(continueWizard).setCertificate(any())
  }

  fun testStrongKeysAdvanceWithoutWarning() {
    val strongKeyStores =
      listOf(
        "RSA-2048" to createKeyStore().apply { addKey(rsaBits = 2048) },
        "RSA-4096" to createKeyStore().apply { addKey(rsaBits = 4096) },
        "EC-256" to createKeyStore().apply { addEcKey(curveName = "secp256r1") },
      )

    for ((label, strongKeyStore) in strongKeyStores) {
      val wizard = setupWizardHelper()
      whenever(wizard.targetType).thenReturn(ExportSignedPackageWizard.BUNDLE)
      val keystoreStep =
        object : KeystoreStep(wizard, facets, SameThreadExecutor.INSTANCE) {
          override fun confirmWeakSigningKey(result: SigningKeyValidator.ValidationResult): Boolean {
            throw AssertionError("Unexpected weak-key warning for $label: $result")
          }
        }
      configureStepWithKeyStore(keystoreStep, strongKeyStore)

      keystoreStep.commitForNext()
      verify(wizard).setCertificate(any())
    }
  }

  fun testWeakKeyWarningDialogButtonsAndWizardNoDoubleDialog() {
    val tempDir = Files.createTempDirectory("weak_key_wizard_test")
    try {
      val ksPath = tempDir.resolve("weak.jks")
      val weakKeyStore = createKeyStore().apply { addKey(rsaBits = 1024) }
      Files.newOutputStream(ksPath).use { weakKeyStore.store(it, KEY_STORE_PASSWORD.toCharArray()) }

      val settings = GenerateSignedApkSettings()
      settings.KEY_STORE_PATH = ksPath.toString()
      settings.KEY_ALIAS = KEY_ALIAS
      settings.REMEMBER_PASSWORDS = false
      ideComponents.replaceProjectService(GenerateSignedApkSettings::class.java, settings)

      val passwordSafeSettings = PasswordSafeSettings()
      passwordSafeSettings.providerType = ProviderType.MEMORY_ONLY
      val passwordSafe = TestPasswordSafeImpl(passwordSafeSettings)
      ideComponents.replaceApplicationService(PasswordSafe::class.java, passwordSafe)

      val dialogMessages = mutableListOf<String>()
      var nextDialogReturnCode = 0 // 0 = Cancel (primary/default), -1 = Escape, 1 = Continue Anyway
      val previousDialog =
        TestDialogManager.setTestDialog(
          TestDialog { message ->
            dialogMessages.add(message)
            nextDialogReturnCode
          }
        )
      try {
        val wizard =
          object : ExportSignedPackageWizard(project, mutableListOf(myAndroidFacet1)) {
            override fun updateStep() = Unit

            fun selectKeystoreStep(): KeystoreStep {
              myCurrentStep = 1
              return (mySteps[1] as KeystoreStep).also { it._init() }
            }
          }
        Disposer.register(testRootDisposable, wizard.disposable)
        val keystoreStep = wizard.selectKeystoreStep()
        keystoreStep.keyStorePathField.text = ksPath.toString()
        keystoreStep.keyStorePasswordField.text = KEY_STORE_PASSWORD
        keystoreStep.keyAliasField.text = KEY_ALIAS
        keystoreStep.keyPasswordField.text = KEY_PASSWORD

        // 1) Primary "Cancel" button (index 0) cancels cleanly with only 1 dialog (no error popup)
        nextDialogReturnCode = 0
        Truth.assertThat(wizard.commitCurrentStep()).isFalse()
        Truth.assertThat(dialogMessages).hasSize(1)
        Truth.assertThat(dialogMessages.single()).contains("RSA (1024 bits)")
        Truth.assertThat(dialogMessages.single()).contains("Create new...")
        Truth.assertThat(dialogMessages.single()).contains("Play App Signing")
        Truth.assertThat(dialogMessages.single()).contains("v3")
        Truth.assertThat(dialogMessages.single()).contains(SigningKeyValidator.APP_SIGNING_DOCS_URL)
        Truth.assertThat(wizard.certificate).isNull()
        Truth.assertThat(wizard.gradleSigningInfo).isNull()

        // 2) Dismissing with Escape (-1) also cancels cleanly with no error popup
        dialogMessages.clear()
        nextDialogReturnCode = -1
        Truth.assertThat(wizard.commitCurrentStep()).isFalse()
        Truth.assertThat(dialogMessages).hasSize(1)
        Truth.assertThat(wizard.certificate).isNull()

        // 3) Secondary "Continue Anyway" button (index 1) proceeds and stores certificate
        dialogMessages.clear()
        nextDialogReturnCode = 1
        Truth.assertThat(wizard.commitCurrentStep()).isTrue()
        Truth.assertThat(dialogMessages).hasSize(1)
        Truth.assertThat(wizard.certificate).isNotNull()
        Truth.assertThat(wizard.gradleSigningInfo).isNotNull()
      } finally {
        awaitPasswordSafeExecutor()
        TestDialogManager.setTestDialog(previousDialog)
      }
    } finally {
      tempDir.toFile().deleteRecursively()
    }
  }

  private fun awaitPasswordSafeExecutor() {
    KeystoreStep.PASSWORD_SAFE_EXECUTOR.submit(EmptyRunnable.getInstance()).get(10, TimeUnit.SECONDS)
  }

  private fun configureStepWithKeyStore(keystoreStep: KeystoreStep, keyStore: KeyStore) {
    keystoreStep.myFileSystem =
      createInMemoryFileSystem().apply {
        val keystorePath = someRoot.resolve(testKeyStorePath).recordExistingFile()
        keyStore.store(keystorePath.outputStream(), KEY_STORE_PASSWORD.toCharArray())
      }
    keystoreStep.keyStorePathField.text = testKeyStorePath
    keystoreStep.keyStorePasswordField.text = KEY_STORE_PASSWORD
    keystoreStep.keyAliasField.text = KEY_ALIAS
    keystoreStep.keyPasswordField.text = KEY_PASSWORD
    keystoreStep._init()
  }

  private class FakeAndroidFacet(module: Module) : AndroidFacet(module, NAME, AndroidFacetConfiguration())

  private fun setupWizardHelper(): ExportSignedPackageWizard {
    val settings = GenerateSignedApkSettings()
    settings.KEY_STORE_PATH = testKeyStorePath
    settings.KEY_ALIAS = KEY_ALIAS
    settings.REMEMBER_PASSWORDS = true

    ideComponents.replaceProjectService(GenerateSignedApkSettings::class.java, settings)

    val passwordSafeSettings = PasswordSafeSettings()
    passwordSafeSettings.providerType = ProviderType.MEMORY_ONLY
    val passwordSafe = TestPasswordSafeImpl(passwordSafeSettings)
    ideComponents.replaceApplicationService(PasswordSafe::class.java, passwordSafe)

    val wizard = mock(ExportSignedPackageWizard::class.java)
    whenever(wizard.project).thenReturn(project)
    return wizard
  }
}
