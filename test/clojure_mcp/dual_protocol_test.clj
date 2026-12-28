(ns clojure-mcp.dual-protocol-test
  "Drives a server the way MCP clients do, over the raw wire format of both the
   initialize-based protocol revisions and 2026-07-28."
  (:require [clojure.data.json :as json]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [clojure-mcp.core :as core]
            [clojure-mcp.file-content :as file-content])
  (:import [io.modelcontextprotocol.spec McpError]
           [java.io BufferedReader File InputStreamReader PipedInputStream
            PipedOutputStream]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files]
           [java.util.concurrent LinkedBlockingQueue TimeUnit]))

(def ^:private echo-tool
  {:name "echo"
   :description "Echoes its input"
   :schema {:type :object
            :properties {:text {:type :string} :times {:type :integer}}
            :required [:text]}
   :annotations {:title "Echo" :read-only? true}
   :tool-fn (fn [_exchange args k]
              (k [(str "echo " (get args "text")) (str "times " (get args "times"))] false))})

(def ^:private failing-tool
  {:name "fail"
   :description "Reports an error"
   :schema {:type :object :properties {}}
   :tool-fn (fn [_ _ k] (k ["it broke"] true))})

(def ^:private greet-prompt
  {:name "greet"
   :description "Greets"
   :arguments [{:name "who" :description "Whom" :required? true}]
   :prompt-fn (fn [_ args k]
                (k {:description "A greeting"
                    :messages [{:role :user :content (str "Hello " (get args "who"))}]}))})

(def ^:private readme-resource
  {:url "custom://readme"
   :name "readme"
   :description "The readme"
   :mime-type "text/markdown"
   :resource-fn (fn [_ _ k] (k ["# Hi"]))})

(defn- with-client
  "Calls `(f send! receive!)` with a running stdio server. `receive!` returns the
   next message from the server, or nil after `timeout-ms`."
  [f]
  (let [server-in (PipedInputStream. 65536)
        to-server (PipedOutputStream. server-in)
        from-server (PipedInputStream. 65536)
        server (core/create-stdio-server {:instructions "Use the REPL"
                                          :in server-in
                                          :out (PipedOutputStream. from-server)})
        received (LinkedBlockingQueue.)]
    (core/add-tool server echo-tool)
    (core/add-tool server failing-tool)
    (core/add-prompt server greet-prompt)
    (core/add-resource server readme-resource)
    (core/start-server server)
    (doto (Thread. #(try
                      (let [reader (BufferedReader. (InputStreamReader. from-server StandardCharsets/UTF_8))]
                        (doseq [line (line-seq reader)]
                          (.put received (json/read-str line :key-fn keyword))))
                      (catch java.io.IOException _)))
      (.setDaemon true)
      (.start))
    (try
      (f (fn send! [message]
           (let [line (if (string? message) message (json/write-str (assoc message :jsonrpc "2.0")))]
             (.write to-server (.getBytes (str line "\n") StandardCharsets/UTF_8))
             (.flush to-server)))
         (fn receive!
           ([] (receive! 10000))
           ([timeout-ms] (.poll received timeout-ms TimeUnit/MILLISECONDS)))
         server)
      (finally
        (.close to-server)))))

(defn- modern
  ([id method] (modern id method {}))
  ([id method params]
   {:id id
    :method method
    :params (assoc params :_meta {"io.modelcontextprotocol/protocolVersion" "2026-07-28"
                                  "io.modelcontextprotocol/clientCapabilities" {}})}))

(defn- initialize! [send! receive!]
  (send! {:id 1 :method "initialize"
          :params {:protocolVersion "2025-11-25"
                   :capabilities {}
                   :clientInfo {:name "test" :version "1"}}})
  (let [response (receive!)]
    (send! {:method "notifications/initialized"})
    response))

(deftest legacy-client-test
  (with-client
    (fn [send! receive! _]
      (let [{:keys [result]} (initialize! send! receive!)]
        (is (= "2025-11-25" (:protocolVersion result)))
        (is (= "Use the REPL" (:instructions result)))
        (is (= "clojure-server" (get-in result [:serverInfo :name]))))
      (send! {:id 2 :method "tools/list" :params {}})
      (let [tools (get-in (receive!) [:result :tools])]
        (is (= ["echo" "fail"] (map :name tools)))
        (is (= ["text"] (get-in (first tools) [:inputSchema :required]))))
      (testing "arguments that don't match the schema still reach the tool"
        (send! {:id 3 :method "tools/call"
                :params {:name "echo" :arguments {:text "a" :times "3"}}})
        (is (= ["echo a" "times 3"]
               (map :text (get-in (receive!) [:result :content])))))
      (send! {:id 4 :method "prompts/get" :params {:name "greet" :arguments {:who "Bo"}}})
      (is (= "Hello Bo" (get-in (receive!) [:result :messages 0 :content :text])))
      (send! {:id 5 :method "resources/read" :params {:uri "custom://readme"}})
      (is (= "# Hi" (get-in (receive!) [:result :contents 0 :text]))))))

(deftest modern-client-test
  (with-client
    (fn [send! receive! _]
      (testing "nothing is sent before the client asks"
        (is (nil? (receive! 300))))
      (send! (modern 1 "server/discover"))
      (let [{:keys [result]} (receive!)]
        (is (= ["2026-07-28"] (:supportedVersions result)))
        (is (= "Use the REPL" (:instructions result)))
        (is (= #{:tools :prompts :resources} (set (keys (:capabilities result))))))
      (send! (modern 2 "tools/list"))
      (let [tools (get-in (receive!) [:result :tools])]
        (is (= ["echo" "fail"] (map :name tools)))
        (is (= {:title "Echo" :readOnlyHint true} (:annotations (first tools))))
        (is (= ["text"] (get-in (first tools) [:inputSchema :required]))))
      (testing "arguments that don't match the schema still reach the tool"
        (send! (modern 3 "tools/call" {:name "echo" :arguments {:text "a" :times "3"}}))
        (let [{:keys [result]} (receive!)]
          (is (= "complete" (:resultType result)))
          (is (false? (:isError result)))
          (is (= ["echo a" "times 3"] (map :text (:content result))))))
      (send! (modern 4 "tools/call" {:name "fail" :arguments {}}))
      (is (true? (get-in (receive!) [:result :isError])))
      (send! (modern 5 "tools/call" {:name "nope" :arguments {}}))
      (is (= -32602 (get-in (receive!) [:error :code])))
      (send! (modern 6 "prompts/list"))
      (is (= [{:name "who" :description "Whom" :required true}]
             (get-in (receive!) [:result :prompts 0 :arguments])))
      (send! (modern 7 "prompts/get" {:name "greet" :arguments {:who "Bo"}}))
      (is (= {:role "user" :content {:type "text" :text "Hello Bo"}}
             (get-in (receive!) [:result :messages 0])))
      (send! (modern 8 "resources/list"))
      (is (= "custom://readme" (get-in (receive!) [:result :resources 0 :uri])))
      (send! (modern 9 "resources/read" {:uri "custom://readme"}))
      (is (= {:uri "custom://readme" :mimeType "text/markdown" :text "# Hi"}
             (get-in (receive!) [:result :contents 0]))))))

(deftest version-negotiation-test
  (with-client
    (fn [send! receive! _]
      (testing "an unknown revision is told which one to use"
        (send! (assoc-in (modern 1 "server/discover")
                         [:params :_meta "io.modelcontextprotocol/protocolVersion"] "2099-01-01"))
        (let [{:keys [error]} (receive!)]
          (is (= -32022 (:code error)))
          (is (= ["2026-07-28"] (get-in error [:data :supported])))))
      (testing "a client may probe with server/discover and still initialize"
        (is (= "2025-11-25"
               (get-in (initialize! send! receive!) [:result :protocolVersion]))))
      (testing "both eras are served on one connection"
        (send! {:id 2 :method "tools/list" :params {}})
        (is (nil? (get-in (receive!) [:result :resultType])))
        (send! (modern 3 "tools/list"))
        (is (= "complete" (get-in (receive!) [:result :resultType])))))))

(deftest malformed-input-test
  (doseq [legacy? [false true]]
    (with-client
      (fn [send! receive! _]
        (when legacy? (initialize! send! receive!))
        (send! "{not json")
        (is (= -32700 (get-in (receive!) [:error :code])))
        (send! "[1]")
        (is (= -32600 (get-in (receive!) [:error :code])))
        (send! (if legacy?
                 {:id 9 :method "tools/list" :params {}}
                 (modern 9 "tools/list")))
        (is (= 9 (:id (receive!))) "the server keeps going")))))

(deftest replaced-tool-test
  (doseq [legacy? [false true]]
    (with-client
      (fn [send! receive! server]
        (if legacy?
          (initialize! send! receive!)
          (do (send! (modern 1 "subscriptions/listen" {:notifications {:toolsListChanged true}}))
              (is (= "notifications/subscriptions/acknowledged" (:method (receive!))))))
        (core/add-tool server (assoc echo-tool :description "New"))
        (is (= "notifications/tools/list_changed" (:method (receive!))))
        (send! (if legacy?
                 {:id 2 :method "tools/list" :params {}}
                 (modern 2 "tools/list")))
        (let [tools (get-in (receive!) [:result :tools])]
          (is (= {"echo" "New" "fail" "Reports an error"}
                 (into {} (map (juxt :name :description)) tools))))))))

(deftest text-file-content-test
  (let [file (doto (File/createTempFile "dual-protocol" ".txt") (.deleteOnExit))]
    (spit file "héllo")
    (is (= "héllo"
           (-> (core/adapt-results [(file-content/->file-response (str file))] false)
               .content first .resource .text)))))

(deftest file-content-test
  (let [file (doto (File/createTempFile "dual-protocol" ".png") (.deleteOnExit))]
    (Files/write (.toPath file)
                 (byte-array (map unchecked-byte [0x89 0x50 0x4E 0x47 0x0D 0x0A 0x1A 0x0A]))
                 (make-array java.nio.file.OpenOption 0))
    (with-client
      (fn [send! receive! server]
        (core/add-tool server (assoc echo-tool
                                     :name "image"
                                     :tool-fn (fn [_ _ k]
                                                (k [(file-content/->file-response (str file))] false))))
        (send! (modern 1 "tools/call" {:name "image" :arguments {}}))
        (let [content (get-in (receive!) [:result :content 0])]
          (is (= "image" (:type content)))
          (is (= "image/png" (:mimeType content)))
          (is (string/starts-with? (:data content) "iVBORw0KGgo")))))))

(defn- request [legacy? id method params]
  (if legacy? {:id id :method method :params params} (modern id method params)))

(deftest tool-calls-run-one-at-a-time-test
  (doseq [legacy? [false true]]
    (with-client
      (fn [send! receive! server]
        (let [running (atom 0)
              most (atom 0)]
          (core/add-tool server (assoc echo-tool
                                       :name "slow"
                                       :tool-fn (fn [_ _ k]
                                                  (swap! most max (swap! running inc))
                                                  (Thread/sleep 50)
                                                  (swap! running dec)
                                                  (k ["done"] false))))
          (when legacy? (initialize! send! receive!))
          (dotimes [i 4]
            (send! (request legacy? (+ 10 i) "tools/call" {:name "slow" :arguments {}})))
          (is (= #{10 11 12 13} (set (repeatedly 4 #(:id (receive!))))))
          (is (= 1 @most)))))))

(deftest cancellation-test
  (with-client
    (fn [send! receive! server]
      (let [started (promise)
            release (promise)
            calls (atom [])]
        (core/add-tool server (assoc echo-tool
                                     :name "wait"
                                     :tool-fn (fn [_ args k]
                                                (swap! calls conj (get args "text"))
                                                (deliver started true)
                                                (swap! calls conj (try @release (catch InterruptedException _ :interrupted)))
                                                (k ["done"] false))))
        (send! (modern 1 "tools/call" {:name "wait" :arguments {:text "running"}}))
        @started
        (send! (modern 2 "tools/call" {:name "wait" :arguments {:text "queued"}}))
        (send! {:method "notifications/cancelled" :params {:requestId 2}})
        (send! {:method "notifications/cancelled" :params {:requestId 1}})
        ;; answered once the cancellations have been read
        (send! (modern 3 "tools/list"))
        (is (= 3 (:id (receive!))))
        (deliver release :finished)
        (send! (modern 4 "tools/call" {:name "echo" :arguments {:text "a"}}))
        (is (= 4 (:id (receive!))) "cancelled calls are not answered")
        (is (= ["running" :finished] @calls))))))

(deftest component-errors-test
  (doseq [legacy? [false true]]
    (with-client
      (fn [send! receive! server]
        (core/add-tool server (assoc echo-tool
                                     :name "throws"
                                     :tool-fn (fn [_ _ _] (throw (ex-info "API key missing" {})))))
        (core/add-tool server (assoc echo-tool
                                     :name "mcp-error"
                                     :tool-fn (fn [_ _ _]
                                                (throw (.build (.message (McpError/builder -32602) "Bad text"))))))
        (core/add-prompt server (assoc greet-prompt
                                       :name "bad-role"
                                       :prompt-fn (fn [_ _ k]
                                                    (future (k {:messages [{:role :nobody :content "x"}]})))))
        (core/add-resource server (assoc readme-resource
                                         :url "custom://nil"
                                         :resource-fn (fn [_ _ k] (future (k [nil])))))
        (when legacy? (initialize! send! receive!))
        (send! (request legacy? 2 "tools/call" {:name "throws" :arguments {}}))
        (is (= {:code -32603 :message "API key missing"} (:error (receive!))))
        (send! (request legacy? 3 "tools/call" {:name "mcp-error" :arguments {}}))
        (is (= {:code -32602 :message "Bad text"} (:error (receive!))))
        (testing "a result that can't be built is reported from any thread"
          (send! (request legacy? 4 "prompts/get" {:name "bad-role" :arguments {:who "Bo"}}))
          (is (= -32603 (get-in (receive!) [:error :code]))))
        (testing "nil text is sent as an empty string"
          (send! (request legacy? 5 "resources/read" {:uri "custom://nil"}))
          (is (= "" (get-in (receive!) [:result :contents 0 :text]))))))))

(deftest unparseable-legacy-message-test
  (with-client
    (fn [send! receive! _]
      (initialize! send! receive!)
      (send! {:id nil :error {:code -32700 :message "Parse error"}})
      (send! {:id 2 :method "tools/list" :params {}})
      (is (= 2 (:id (receive!)))))))

(deftest large-message-test
  (doseq [legacy? [false true]]
    (with-client
      (fn [send! receive! server]
        (core/add-tool server (assoc echo-tool
                                     :name "length"
                                     :tool-fn (fn [_ args k] (k [(str (count (get args "text")))] false))))
        (when legacy? (initialize! send! receive!))
        (let [text (string/join (repeat (* 17 1024 1024) \a))]
          (send! (request legacy? 2 "tools/call" {:name "length" :arguments {:text text}}))
          (is (= (str (count text))
                 (get-in (receive! 30000) [:result :content 0 :text]))))))))

(deftest close-server-test
  (with-client
    (fn [send! receive! server]
      (let [live-threads (fn [] (->> (keys (Thread/getAllStackTraces))
                                     (filter #(and (.isAlive ^Thread %) (not (.isDaemon ^Thread %))))
                                     set))
            before (live-threads)]
        (initialize! send! receive!)
        (send! (modern 2 "tools/call" {:name "echo" :arguments {:text "a"}}))
        (is (= 2 (:id (receive!))))
        (core/close-server server)
        (send! (modern 3 "tools/list"))
        (is (nil? (receive! 300)))
        (testing "its threads that would keep the JVM alive are gone"
          (is (loop [tries 50]
                (cond
                  ;; the legacy reader was started before `before` was taken
                  (< (count (live-threads)) (count before)) true
                  (zero? tries) false
                  :else (do (Thread/sleep 100) (recur (dec tries)))))))))))
