JAVA ?= java
OUT  := out/classes

.PHONY: all compile clean run

all: compile

# Delegates to scripts/build.sh so command-line and make builds stay identical.
compile:
	bash scripts/build.sh

clean:
	rm -rf out

# Starts one component in the foreground, e.g.:
#   make run ARGS="transaction.launcher.TmMain"
run:
	$(JAVA) -cp $(OUT) $(ARGS)