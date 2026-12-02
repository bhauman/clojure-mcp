(ns clojure-mcp.tools.eval.discovery
  "The error clojure_eval gives when no nREPL port resolves. A bare
   \"no port\" is a dead end for an agent, so this lists the nREPL servers
   running on the machine and any configured :start-repl-hint."
  (:require
   [clojure.string :as string]
   [clojure-mcp.config :as config]
   [clojure-mcp.tool-system :as tool-system]
   [clojure-mcp.tools.eval.deadline :as deadline]
   [clojure-mcp.tools.nrepl-ports.core :as ports]
   [clojure-mcp.tools.nrepl-ports.tool]
   [taoensso.timbre :as log]))

(def scan-deadline-ms
  "The scan connects to every listening JVM port; bound it so a wedged
   server can't hold up the error."
  10000)

(defn- running-nrepls
  "The list_nrepl_ports listing for dir, or nil when the scan fails, times
   out, or finds no live server."
  [dir]
  (try
    (let [found (deadline/call-with-deadline
                 "nREPL port scan" scan-deadline-ms
                 #(ports/discover-nrepl-ports dir)
                 (constantly nil))]
      (when (some :valid found)
        (first (:result (tool-system/format-results {:tool-type :list-nrepl-ports} found)))))
    (catch Exception e
      (log/warn e "nREPL port scan failed")
      nil)))

(defn no-nrepl-message
  "Error message for a clojure_eval call with no resolvable port."
  [nrepl-client-map project-dir]
  (let [listing (running-nrepls project-dir)
        hints (config/get-start-repl-hints nrepl-client-map)]
    (string/join
     "\n\n"
     (cond-> [(str "No nREPL port available for " project-dir
                   ": no `port` argument, no configured port, and no .nrepl-port file.")]
       listing (conj (str listing
                          "\n\nTo use one of these, retry with `port: <n>`. A server under another"
                          " directory belongs to a different project's JVM."))
       (not listing) (conj "No running nREPL servers were found.")
       (seq hints) (conj (str "This project's REPL is started with: "
                              (string/join " | " hints)))
       (empty? hints) (conj "Start this project's nREPL server, then retry.")))))
