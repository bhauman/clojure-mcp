(ns clojure-mcp.version-test
  (:require [clojure.test :refer [deftest is]]
            [clojure-mcp.version :as version]))

(deftest version-matches-latest-changelog-release
  (let [latest (second (re-find #"(?m)^## \[(\d+\.\d+\.\d+)\]" (slurp "CHANGELOG.md")))]
    (is (= latest version/version)
        "Bump clojure-mcp.version/version when adding a release to CHANGELOG.md")))
