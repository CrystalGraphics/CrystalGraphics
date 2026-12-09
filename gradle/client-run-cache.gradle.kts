// The configuration cache, on for dev client and harness runs: gradle.properties turns it on, and every task of any
// other build opts out, which Gradle answers by building without it. Little else has been checked with it.

var invoked: Gradle = gradle
while (invoked.parent != null) invoked = invoked.parent!!

if (invoked.startParameter.taskNames.none { it.substringAfterLast(':') in setOf("runClient", "runHarness") }) {
    allprojects { tasks.configureEach { notCompatibleWithConfigurationCache("on for runClient and runHarness only") } }
}
