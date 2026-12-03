IMAGE := haskell:9.4.7-slim

.PHONY: build test clean

build:
	docker run --rm --user "$$(id -u):$$(id -g)" -e HOME=/tmp \
	  -v "$(CURDIR)":/src -w /src $(IMAGE) \
	  ghc -O2 -optl-s -outputdir /tmp/build -o dng-check dng-check.hs

test: build
	./test/run-tests.sh

clean:
	rm -f dng-check *.o *.hi
	rm -rf test/fixtures
