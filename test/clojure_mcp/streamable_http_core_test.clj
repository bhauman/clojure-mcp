(ns clojure-mcp.streamable-http-core-test
  "Checks that one HTTP endpoint serves clients of both the initialize-based
   protocol revisions and 2026-07-28."
  (:require [clojure.data.json :as json]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [clojure-mcp.core :as core]
            [clojure-mcp.streamable-http-core :as http-core])
  (:import [java.net InetAddress NetworkInterface Socket URI]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers
            HttpResponse HttpResponse$BodyHandlers]
           [org.eclipse.jetty.server ServerConnector]))

(def ^:private echo-tool
  {:name "echo"
   :description "Echoes its input"
   :schema {:type :object :properties {:text {:type :string}} :required [:text]}
   :tool-fn (fn [_ args k] (k [(get args "text")] false))})

(def ^:dynamic *port* nil)

(def ^:dynamic *mcp-server* nil)

(use-fixtures :each
  (fn [run-tests]
    (let [{:keys [provider-servlet mcp-server]} (http-core/mcp-streamable-http-server
                                                 "Use the REPL"
                                                 {:allowed-origins ["https://allowed.example"]})
          server (http-core/create-http-server provider-servlet http-core/default-http-host 0)]
      (core/add-tool mcp-server echo-tool)
      (.start server)
      (try
        (binding [*port* (.getLocalPort ^ServerConnector (first (.getConnectors server)))
                  *mcp-server* mcp-server]
          (run-tests))
        (finally
          (.stop server))))))

(defn- post
  "POSTs a JSON-RPC message, returning :status, :session and the parsed :body,
   which may arrive as JSON or as a server-sent event."
  [headers message]
  (let [builder (-> (HttpRequest/newBuilder (URI. (str "http://localhost:" *port* "/mcp")))
                    (.header "Content-Type" "application/json")
                    (.header "Accept" "application/json, text/event-stream")
                    (.POST (HttpRequest$BodyPublishers/ofString
                            (json/write-str (assoc message :jsonrpc "2.0")))))
        _ (doseq [[k v] headers] (.header builder k v))
        ^HttpResponse response (.send (HttpClient/newHttpClient) (.build builder)
                                      (HttpResponse$BodyHandlers/ofString))
        body (.body response)
        json-text (or (some->> (string/split-lines body)
                               (some #(second (re-matches #"data: ?(.*)" %))))
                      body)]
    {:status (.statusCode response)
     :session (.orElse (.firstValue (.headers response) "Mcp-Session-Id") nil)
     :body (when (string/starts-with? json-text "{")
             (json/read-str json-text :key-fn keyword))}))

(defn- post-modern [headers method params]
  (post (merge {"MCP-Protocol-Version" "2026-07-28" "Mcp-Method" method} headers)
        {:id 1
         :method method
         :params (assoc params :_meta {"io.modelcontextprotocol/protocolVersion" "2026-07-28"
                                       "io.modelcontextprotocol/clientCapabilities" {}})}))

(deftest legacy-client-test
  (let [{:keys [status session body]}
        (post {} {:id 1 :method "initialize"
                  :params {:protocolVersion "2025-11-25"
                           :capabilities {}
                           :clientInfo {:name "test" :version "1"}}})
        headers {"Mcp-Session-Id" session "MCP-Protocol-Version" "2025-11-25"}]
    (is (= 200 status))
    (is (some? session))
    (is (= "2025-11-25" (get-in body [:result :protocolVersion])))
    (is (= 202 (:status (post headers {:method "notifications/initialized"}))))
    (is (= [{:type "text" :text "hi"}]
           (get-in (post headers {:id 2 :method "tools/call"
                                  :params {:name "echo" :arguments {:text "hi"}}})
                   [:body :result :content])))))

(deftest modern-client-test
  (let [{:keys [status session body]} (post-modern {} "server/discover" {})]
    (is (= 200 status))
    (is (nil? session))
    (is (= ["2026-07-28"] (get-in body [:result :supportedVersions])))
    (is (= "Use the REPL" (get-in body [:result :instructions]))))
  (is (= [{:type "text" :text "hi"}]
         (get-in (post-modern {"Mcp-Name" "echo"} "tools/call"
                              {:name "echo" :arguments {:text "hi"}})
                 [:body :result :content])))
  (testing "a request without the routing headers is told so in its own revision"
    (let [{:keys [status body]} (post {"MCP-Protocol-Version" "2026-07-28"}
                                      {:id 1 :method "tools/list" :params {}})]
      (is (= 400 status))
      (is (= -32020 (get-in body [:error :code]))))))

(deftest origin-test
  (doseq [[origin status] {"http://localhost:3000" 200
                           "https://127.0.0.1" 200
                           "https://allowed.example" 200
                           "https://example.com" 403
                           "http://localhost.example.com" 403
                           "null" 403}
          :let [headers {"Origin" origin}]]
    (testing origin
      (is (= status (:status (post-modern headers "tools/list" {}))))
      (is (= status (:status (post headers {:id 1 :method "initialize"
                                            :params {:protocolVersion "2025-11-25"
                                                     :capabilities {}
                                                     :clientInfo {:name "test" :version "1"}}})))))))

(deftest listens-on-loopback-only-test
  (doseq [^InetAddress address (mapcat #(enumeration-seq (.getInetAddresses ^NetworkInterface %))
                                       (enumeration-seq (NetworkInterface/getNetworkInterfaces)))
          :when (and (instance? java.net.Inet4Address address)
                     (not (.isLoopbackAddress address)))]
    (is (thrown? java.io.IOException
                 (with-open [socket (Socket.)]
                   (.connect socket (java.net.InetSocketAddress. address (int *port*)) 2000)))
        (str address))))

(deftest close-server-test
  (is (= 200 (:status (post-modern {} "tools/list" {}))))
  (core/close-server *mcp-server*)
  (is (= 503 (:status (post-modern {} "tools/list" {}))))
  (is (= 503 (:status (post {} {:id 1 :method "initialize" :params {}})))))
