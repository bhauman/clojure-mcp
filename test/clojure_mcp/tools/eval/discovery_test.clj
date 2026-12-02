(ns clojure-mcp.tools.eval.discovery-test
  (:require [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [clojure-mcp.config :as config]
            [clojure-mcp.config.schema :as schema]
            [clojure-mcp.tools.eval.discovery :as discovery]
            [clojure-mcp.tools.nrepl-ports.core :as ports]))

(defn- client-map [cfg]
  {::config/config cfg})

(deftest start-repl-hint-config
  (testing "schema accepts a string or a vector, rejects blanks"
    (is (schema/valid? {:start-repl-hint "bb nrepl"}))
    (is (schema/valid? {:start-repl-hint ["bb nrepl" "clj -M:nrepl"]}))
    (is (not (schema/valid? {:start-repl-hint ""}))))
  (testing "getter normalizes to a vector"
    (is (= ["x"] (config/get-start-repl-hints (client-map {:start-repl-hint "x"}))))
    (is (= ["a" "b"] (config/get-start-repl-hints (client-map {:start-repl-hint ["a" "b"]}))))
    (is (= [] (config/get-start-repl-hints (client-map {}))))))

(deftest no-nrepl-message-test
  (testing "nothing running, no hint"
    (with-redefs [ports/discover-nrepl-ports (constantly [])]
      (let [msg (discovery/no-nrepl-message (client-map {}) "/proj")]
        (is (string/includes? msg "No nREPL port available for /proj"))
        (is (string/includes? msg "No running nREPL servers were found."))
        (is (string/includes? msg "Start this project's nREPL server")))))
  (testing "running servers are listed and the hint is shown"
    (with-redefs [ports/discover-nrepl-ports
                  (constantly [{:host "localhost" :port 7888 :valid true :env-type :clj
                                :project-dir "/other" :matches-cwd false}])]
      (let [msg (discovery/no-nrepl-message (client-map {:start-repl-hint ["bb nrepl"]}) "/proj")]
        (is (string/includes? msg "localhost:7888 (clj) - /other"))
        (is (string/includes? msg "retry with `port: <n>`"))
        (is (string/includes? msg "This project's REPL is started with: bb nrepl"))
        (is (not (string/includes? msg "Start this project's nREPL server"))))))
  (testing "a failing scan still yields a message"
    (with-redefs [ports/discover-nrepl-ports (fn [_] (throw (Exception. "boom")))]
      (is (string/includes? (discovery/no-nrepl-message (client-map {}) "/proj")
                            "No running nREPL servers were found.")))))
