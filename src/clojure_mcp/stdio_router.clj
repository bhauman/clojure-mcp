(ns clojure-mcp.stdio-router
  "Splits one stdio connection between two MCP servers: one for protocol
   revision 2026-07-28 (\"modern\") and one for the earlier revisions (\"legacy\").

   Each server gets its own pair of streams. A message goes to the legacy server
   when the client has opened with `initialize` and the message doesn't name a
   protocol version in `_meta`; everything else goes to the modern server."
  (:require [taoensso.timbre :as log])
  (:import [io.modelcontextprotocol.json McpJsonMapper]
           [io.modelcontextprotocol.modern
            JsonRpc
            JsonRpc$JSONRPCNotification
            JsonRpc$JSONRPCRequest
            McpSchema$MetaKeys
            McpStdio]
           [java.io
            BufferedReader
            ByteArrayOutputStream
            IOException
            InputStream
            InputStreamReader
            OutputStream
            PipedInputStream
            PipedOutputStream]
           [java.nio.charset StandardCharsets]
           [java.util Map]))

(def ^:private pipe-size (* 64 1024))

(defn- names-protocol-version? [params]
  (and (instance? Map params)
       (let [meta-map (.get ^Map params "_meta")]
         (and (instance? Map meta-map)
              (some? (.get ^Map meta-map McpSchema$MetaKeys/PROTOCOL_VERSION))))))

(defn- classify
  "Returns :modern or :initialize for a message that decides its own
   era, :unspecified for one that follows the connection's, or :malformed."
  [json-mapper line]
  (try
    (let [message (JsonRpc/deserializeMessage json-mapper line)
          request? (instance? JsonRpc$JSONRPCRequest message)
          params (cond
                   request? (.params ^JsonRpc$JSONRPCRequest message)
                   (instance? JsonRpc$JSONRPCNotification message)
                   (.params ^JsonRpc$JSONRPCNotification message))]
      (cond
        (names-protocol-version? params) :modern
        (and request? (= "initialize" (.method ^JsonRpc$JSONRPCRequest message))) :initialize
        :else :unspecified))
    (catch Exception _ :malformed)))

(defn- message-output
  "An OutputStream that buffers until flushed, then writes to `out` in one piece
   so that the two servers' messages never interleave. Discards its content
   while `open?` returns false."
  ^OutputStream [^OutputStream out open?]
  (proxy [ByteArrayOutputStream] []
    (flush []
      (let [^ByteArrayOutputStream this this]
        (when (open?)
          (locking out
            (.writeTo this out)
            (.flush out)))
        (.reset this)))))

(defn create
  "Creates a router over the InputStream `in` and OutputStream `out`.

   Returns a map with the streams for each server, {:in ... :out ...} under
   :legacy and :modern. Nothing is read from `in` until `start`."
  [{:keys [^InputStream in ^OutputStream out ^McpJsonMapper json-mapper]}]
  (let [legacy-in (PipedInputStream. (int pipe-size))
        modern-in (PipedInputStream. (int pipe-size))
        ;; The legacy server announces list changes to any client as components
        ;; are registered. A 2026-07-28 client must not see those, so nothing it
        ;; writes goes out before the client has sent `initialize`.
        legacy? (atom false)]
    {:in in
     :json-mapper json-mapper
     :legacy? legacy?
     :legacy {:in legacy-in :out (message-output out #(deref legacy?))}
     :modern {:in modern-in :out (message-output out (constantly true))}
     :legacy-sink (PipedOutputStream. legacy-in)
     :modern-sink (PipedOutputStream. modern-in)}))

(defn- forward [^PipedOutputStream sink ^String line]
  (try
    (.write sink (.getBytes (str line "\n") StandardCharsets/UTF_8))
    (.flush sink)
    (catch IOException e
      (log/warn e "Dropping a message for an MCP server that has shut down"))))

(defn- route-lines [{:keys [^InputStream in json-mapper legacy? legacy-sink modern-sink]}]
  (try
    (let [reader (BufferedReader. (InputStreamReader. in StandardCharsets/UTF_8))]
      (loop []
        (when-let [line (McpStdio/readLine reader McpStdio/DEFAULT_INPUT_MAX_SIZE)]
          (when-not (.isBlank ^String line)
            (let [kind (classify json-mapper line)]
              (when (= :initialize kind)
                (reset! legacy? true))
              ;; Malformed input also goes to the modern server: it answers with
              ;; a JSON-RPC error, where the legacy server would stop reading.
              (forward (if (or (= :initialize kind)
                               (and (= :unspecified kind) @legacy?))
                         legacy-sink
                         modern-sink)
                       line)))
          (recur))))
    (catch IOException e
      (log/warn e "Reading from the MCP client failed"))
    (finally
      ;; Both servers shut down at the end of their input.
      (.close ^PipedOutputStream legacy-sink)
      (.close ^PipedOutputStream modern-sink))))

(defn start
  "Starts routing on a new thread, which keeps the JVM alive until the client
   closes the connection. Returns the thread."
  ^Thread [router]
  (doto (Thread. ^Runnable #(route-lines router) "mcp-stdio-router")
    (.start)))
