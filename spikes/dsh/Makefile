MVN ?= mvn
MVN_ARGS ?=

.PHONY: test
test:
	$(MVN) $(MVN_ARGS) test
	node --test policy.test.mjs
