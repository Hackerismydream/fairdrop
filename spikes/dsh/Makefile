.PHONY: test
test:
	mvn -s "$${FAIRDROP_MAVEN_SETTINGS:?set FAIRDROP_MAVEN_SETTINGS to the Maven settings file}" test
	node --test policy.test.mjs
