# Analyse de la CI Android du 6 décembre 2026

## Diagnostic établi

L’artefact `Utterlane-android-test-failure`, ID `15994383308`, a été téléchargé et ses 166 rapports XML inspectés. Son SHA-256 est `fa9af54813292224a4a1add6c7715437b38c0bce0d25ee696d906477033c7334`, conforme aux métadonnées GitHub. Total : 814 cas, 786 réussites, 28 échecs, 0 erreur XML et 0 cas ignoré.

Les 28 échecs ont la même cause finale : HTTP 429 (Too Many Requests) depuis `repo.maven.apache.org` lors du téléchargement d’un POM ou de son SHA-512 pour `org.robolectric:android-all-instrumented`. Chaque échec est un cas synthétique `classMethod` : Robolectric ne peut pas initialiser le runner et construire ses enfants. Aucun des 28 rapports ne démontre une assertion applicative défaillante.

Les versions initialement demandées correspondent à Android API 28 (20 classes), 29 (1), 31 (3) et 36 (4). Certaines classes auraient ensuite été exécutées sur plusieurs SDK. Le SDK de compilation 37 n’est pas un SDK demandé par les tests actuels.

## Réconciliation des 1 265 tests locaux et des 814 cas CI

Les 28 classes contiennent 479 invocations après expansion des annotations `@Config`, y compris les surcharges au niveau des méthodes. Le recomptage des sources et celui des XML donnent exactement :

`786 tests réussis + 479 invocations non exécutées = 1 265 tests attendus`

`786 tests réussis + 28 erreurs synthétiques classMethod = 814 cas CI`

L’écart de 451 correspond à `479 − 28`. Il ne traduit ni une désactivation de 451 tests ni une preuve de régression de la concurrence.

Le rapport local versionné indique Windows et une commande `gradlew.bat ... --offline`, avec une troisième exécution complète réussie après des échecs intermittents de fichiers/leases. Ces échecs locaux sont distincts des 429 constatés sur GitHub. Un environnement local déjà approvisionné peut réussir pendant qu’un runner CI doit encore télécharger les JAR Robolectric. `--offline` de Gradle ne configure pas à lui seul le résolveur réseau indépendant de Robolectric.

## Les 28 classes concernées

Le dernier nombre représente les invocations attendues, pas des assertions exécutées et échouées. Le JAR indiqué est celui dont l’échec a empêché l’initialisation de la classe.

| Classe, sous `io.github.lrq3000.utterlane` | Version du JAR | Invocations attendues |
| --- | --- | ---: |
| `asr.AudioRecorderArchivalConfigurationTest` | `9-robolectric-4913185-2-i7` | 1 |
| `asr.DictionaryDefaultsTest` | `9-robolectric-4913185-2-i7` | 3 |
| `asr.InterruptedFilePrefixTest` | `16-robolectric-13921718-i7` | 4 |
| `asr.LiveSpeakerSwitchTest` | `9-robolectric-4913185-2-i7` | 5 |
| `asr.ModelDownloadScreenTest` | `9-robolectric-4913185-2-i7` | 2 |
| `asr.ModelResumeTest` | `9-robolectric-4913185-2-i7` | 8 |
| `asr.ReduxSelectionTest` | `9-robolectric-4913185-2-i7` | 3 |
| `audio.AndroidAudioInputDevicesTest` | `12-robolectric-7732740-i7` | 21 |
| `audio.AndroidCaptureRouteTest` | `9-robolectric-4913185-2-i7` | 55 |
| `audio.ExplicitCaptureRouteTest` | `12-robolectric-7732740-i7` | 64 |
| `audio.HfpCaptureIntegrationTest` | `12-robolectric-7732740-i7` | 9 |
| `audio.HfpMicrophoneRouteTest` | `9-robolectric-4913185-2-i7` | 124 |
| `audio.MicrophoneCaptureConfigurationTest` | `9-robolectric-4913185-2-i7` | 24 |
| `onboarding.OnboardingModelSelectionTest` | `16-robolectric-13921718-i7` | 2 |
| `onboarding.OnboardingSystemSettingsTest` | `16-robolectric-13921718-i7` | 5 |
| `service.FloatingMicServiceTest` | `9-robolectric-4913185-2-i7` | 53 |
| `service.StreamingTextTargetTest` | `16-robolectric-13921718-i7` | 5 |
| `settings.FloatingAvailabilityTest` | `9-robolectric-4913185-2-i7` | 4 |
| `settings.HfpPermissionStateTest` | `9-robolectric-4913185-2-i7` | 8 |
| `transcribe.AudioDecoderTest` | `9-robolectric-4913185-2-i7` | 18 |
| `transcribe.AudioPlaybackControllerTest` | `9-robolectric-4913185-2-i7` | 39 |
| `transcribe.DialogAudioActionsTest` | `9-robolectric-4913185-2-i7` | 3 |
| `transcribe.DialogStorageFailureTest` | `9-robolectric-4913185-2-i7` | 3 |
| `transcribe.FileTranscriptionEntryTest` | `9-robolectric-4913185-2-i7` | 3 |
| `transcribe.ImportBatchRecoveryTest` | `10-robolectric-5803371-i7` | 4 |
| `transcribe.QueueQuitAdmissionTest` | `9-robolectric-4913185-2-i7` | 1 |
| `ui.KeyboardSettingsPromptTest` | `9-robolectric-4913185-2-i7` | 3 |
| `util.StorageFailureTest` | `9-robolectric-4913185-2-i7` | 5 |
| **Total** | | **479** |

## Concurrence et historique

Le code concurrent a été introduit par `9ca1496ab2c71d36a9ce61825fcd1292c55a5cb5`, puis accompagné du rapport dans `eda5dbe630347cd68b24356a612d1146a56f1b3e`. La première consultation de l’historique GitHub, des branches et de la référence distante `main` n’avait trouvé aucun commit ultérieur sur `main`.

Lors du contrôle précédant le push autorisé, `main` avait avancé à `4a20b71c047504ffcf718a18a659ce03c3f457a2` (`chore(release): bump version to 2.6.0`, 6 décembre 2026 à 19 h 39 CET). Ce commit modifie uniquement la version Android (2.6.0, code 241) et les changelogs ; il ne corrige pas les échecs analysés. Il a été intégré sans conflit dans la branche de correctifs afin de préserver la version actuelle du projet. Aucun tag ni aucune version n’est publié par cette opération.

L’artefact CI contient déjà 88 réussites dans les dix classes citées par le rapport local : DiarizedWindowProcessorOverlapTest (8), DiarizedWindowProcessorTest (32), DiarizedFinalizationTest (4), DiarizationParityTest (1), TranscriptionSessionLifecycleTest (15), WorkerSpeakerFinalizationTest (5), WorkerSpeakerStreamTest (2), RecognitionProgressReporterTest (5), SpeakerTextTest (14), TranscriptStoreTest (2).

Le correctif ne modifie aucun fichier de `app/src/main` ni de `app/src/test`. Il conserve l’exécuteur de labels, une tâche active et une en attente, l’ASR sur le thread appelant, l’ordre du PCM et le budget d’attente de labels de 250 ms. Ce budget concerne l’attente des labels, pas la durée totale de reconnaissance. Les résultats verts ne sont pas un benchmark. En complément, le seuil actuel de 3 000 ms dans `speakerPushStartsBeforeAsrAndAHangingPushDoesNotBlockText` est plus permissif que le blocage de 2 secondes de sa fixture : cette assertion temporelle seule ne garantit pas le budget de 250 ms. Son durcissement est une amélioration de couverture distincte, pas une cause des 28 échecs.

## Correctif minimal des dépendances de test

`app/build.gradle.kts` ajoute une configuration résoluble, non transitive et non consommable par SDK pour les quatre coordonnées exactes attendues par Robolectric 4.17 (instrumentation i7). Des configurations séparées sont nécessaires : quatre versions du même module dans une seule configuration seraient normalement ramenées à la version retenue par résolution des conflits.

La tâche `:app:prepareRobolectricSdks` copie les quatre JAR dans `app/build/robolectric-sdks`. Les tâches de tests en dépendent, déclarent le répertoire comme entrée et transmettent `robolectric.dependency.dir` au JVM de test. Cela utilise le mécanisme officiel de résolution locale Robolectric et le cache Gradle déjà conservé par `actions/setup-java` dans les deux workflows. Une compilation APK seule ne dépend pas de cette tâche.

La récupération initiale reste tributaire de Maven : ce changement supprime les téléchargements réseau pendant l’initialisation des tests, mais ne rend pas Maven toujours disponible. Un autre run de la version 2.5.2 (`47591591107`) a également reçu des 429 dans le résolveur Gradle lui-même, pour JUnit et `nativeruntime-dist-compat`. En cas de persistance sur cache froid, attendre la fin de la limitation ou utiliser un miroir maîtrisé est nécessaire ; éviter les boucles de relance immédiate. Vérifier la carte des JAR lors d’un changement de Robolectric ou des SDK de test.

## Signature, problème indépendant

Les jobs release de `47587949388` (2.5.1) et `47591591151` (2.5.2) ont réussi leur étape de tests/construction APK et AAB, puis échoué dans `tools/sign_release.py`, à la vérification initiale des paramètres. Les logs contiennent respectivement `RELEASE_TAG: v2.5.1` et `RELEASE_TAG: v2.5.2`, deux tags acceptés par le validateur. Le job de signature du run `47591602647` échoue au même contrôle.

Conclusion certaine : au moins un des quatre paramètres de signature était absent ou vide pour ces jobs ; le tag n’était pas absent. Les logs ne permettent pas d’établir lequel, ni pourquoi la configuration ne le rendait pas disponible. Ce stade précède le décodage du keystore et les commandes de signature : il ne prouve aucun mauvais mot de passe, alias invalide ou certificat défectueux.

Les deux workflows utilisent bien `environment: release` et les mêmes noms : `UTTERLANE_KEYSTORE_BASE64`, `UTTERLANE_STORE_PASSWORD`, `UTTERLANE_KEY_ALIAS`, `UTTERLANE_KEY_PASSWORD`. Le workflow par tag utilise `github.ref_name`; celui déclenché par publication utilise `github.event.release.tag_name`. Le contrat du helper attend du Base64, tandis que la signature locale Gradle utilise `UTTERLANE_KEYSTORE`, un chemin de fichier : ces deux contrats ne sont pas interchangeables.

Un mainteneur doit vérifier dans les paramètres GitHub que ces quatre noms existent et sont accessibles à l’environnement `release` et aux tags concernés, ainsi que l’accès du dépôt si leur origine est organisationnelle. Aucune valeur n’est à envoyer dans le chat, les logs ou le dépôt. Aucune API de secrets n’a été consultée et aucun secret n’a été demandé.

Le correctif extrait `ReleaseSigner.validate_environment()` et ajoute `--check-config`. Les deux jobs release le lancent après checkout, avant l’installation des outils de signature (et avant le build coûteux pour le workflow par tag). Il rapporte uniquement les noms fixes des variables absentes et valide la syntaxe du tag. Il ne décode pas la clé, ne valide pas les mots de passe et ne signe rien. Le contrôle est aussi conservé dans `sign()` pour empêcher un contournement. Il ne configure pas les secrets GitHub à la place du mainteneur et ne garantit pas à lui seul une signature réelle réussie.

## Validation effectuée

- Inspection des 166 XML, de toutes les causes des 28 échecs et des 88 tests ciblés : effectuée sur l’artefact GitHub réel.
- Recompte des 479 invocations dans les sources : concordance exacte.
- Avant changement : 16 tests Python réussis. Après changement : `python3 -m unittest discover -s tools/tests -q`, 19 tests réussis.
- Les nouveaux tests couvrent les cinq paramètres absents individuellement, l’absence de valeurs dans les diagnostics, le rejet d’un tag non release et le CLI de contrôle sans SDK, artefacts ou décodage Base64.
- Les tests existants du flux de signature simulé restent verts ; aucune vraie signature n’a été exécutée.
- Deux fichiers YAML chargés par PyYAML ; contrôle du job `release`, de l’ordre des étapes et de l’identité des variables entre préflight et signature : réussi.
- `git diff --check` : réussi.
- `./gradlew --version --console=plain` : bloqué au téléchargement de Gradle 9.4.1 avec `java.net.SocketException: Network is unreachable`. Aucun SDK Android ni cache Gradle préexistant n’a été trouvé. La compilation du DSL modifié et la suite Android après correction restent donc à exécuter ; aucun résultat vert post-correctif Android n’est revendiqué.

## Commandes de validation sur un environnement Android préparé

Exécuter depuis la racine du worktree après installation de JDK 21, SDK platform 37, build-tools 36.0.0, NDK 28.2.13676358 et CMake 3.22.1, et préparation des dépendances natives habituelles :

```sh
python3 -m unittest discover -s tools/tests -q
./gradlew :app:prepareRobolectricSdks --console=plain
./gradlew :app:testDebugUnitTest --tests 'io.github.lrq3000.utterlane.asr.DiarizedWindowProcessorOverlapTest' --tests 'io.github.lrq3000.utterlane.asr.DiarizedWindowProcessorTest' --tests 'io.github.lrq3000.utterlane.asr.DiarizedFinalizationTest' --tests 'io.github.lrq3000.utterlane.asr.RecognitionProgressReporterTest' --console=plain
./gradlew testDebugUnitTest assembleDebug assembleRelease bundleRelease --console=plain --quiet
python3 tools/release_artifacts.py app/build/outputs/apk/release/app-release-unsigned.apk app/build/outputs/bundle/release/app-release.aab
```

Après un premier approvisionnement complet, répéter `:app:testDebugUnitTest --offline` dans un environnement sans réseau permet de contrôler l’absence de téléchargements Robolectric runtime. Une tâche déjà `UP-TO-DATE` ne constitue pas une nouvelle exécution des assertions ; lancer ce contrôle sur une autre copie de travail sans sorties de tests, partageant le cache Gradle, si une preuve d’exécution hors réseau est nécessaire.

Dans le contexte sécurisé du job release, avec les paramètres déjà injectés par GitHub et sans afficher leur contenu :

```sh
python3 tools/sign_release.py --check-config
```

Ce contrôle n’effectue aucune signature ni publication. Les commandes de signature ou de relance de jobs release ne sont volontairement pas exécutées pendant cette analyse.

## Sources inspectées

- CI concernée : https://github.com/lrq3000/Utterlane/actions/runs/47666359596
- Artefact : https://github.com/lrq3000/Utterlane/actions/runs/47666359596/artifacts/15994383308
- Commit et rapport local : https://github.com/lrq3000/Utterlane/commit/eda5dbe630347cd68b24356a612d1146a56f1b3e ; `docs/wrap-ups/performance/label-decoupling-2026-12-06.md`.
- CI 2.5.1 : https://github.com/lrq3000/Utterlane/actions/runs/47587949388
- CI 2.5.2 par tag : https://github.com/lrq3000/Utterlane/actions/runs/47591591151
- CI 2.5.2 par publication : https://github.com/lrq3000/Utterlane/actions/runs/47591602647
- 429 dans Gradle sur un autre run 2.5.2 : https://github.com/lrq3000/Utterlane/actions/runs/47591591107
- Mécanisme officiel Robolectric : https://robolectric.org/blog/2023/11/11/improving-android-all-downloading/ et https://robolectric.org/configuring/.
