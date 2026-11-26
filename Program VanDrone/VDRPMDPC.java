/*
 * VDRPMDPC.java - ACO vs ABC, dataset Semi-Urban 20/40/60/100.
 * Satu file Java + dua CSV untuk instans yang sedang diuji.
 *
 * UBAH CUKUP SATU BARIS DATASET DI BAWAH:
 *   "Semi-Urban_20" -> "Semi-Urban_40" / "Semi-Urban_60" / "Semi-Urban_100"
 *
 * CSV: Van_Semi-Urban_XX.csv dan Drone_Semi-Urban_XX.csv
 * Harus berada di folder yang sama dengan file Java (atau subfolder Data).
 * Jalankan: java VDRPMDPC.java
 * Pilot:    java VDRPMDPC.java --pilot
 * Baterai: java VDRPMDPC.java --battery 1680
 *
 * Eksperimen: populasi 20/50/100, iterasi maksimum 100, 10 run (seed 1-10).
 * Objective: waktu penyelesaian pengiriman (detik), fitness=1/objective.
 * Output: tabel proses iterasi, konfigurasi terbaik, dan rute.
 * Waktu tabel: durasi per iterasi; baris pertama termasuk inisialisasi.
 *
 * ASUMSI MODEL (bukan reproduksi persis model jurnal):
 * K=1 van, M=1 drone, beberapa sortie berurutan; 1 pelanggan per sortie.
 * Kecepatan van/drone 40/60 km/jam (asumsi implementasi sebelumnya).
 * Persiapan drone dapat overlap dengan pelayanan van, tanpa time window.
 */
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class VDRPMDPC {
    static final Locale LOCALE = Locale.US;
    // ================== GANTI DATASET DI SINI SAJA ==================
    static final String DATASET = "Semi-Urban_100";
    // Pilihan: "Semi-Urban_20", "Semi-Urban_40", "Semi-Urban_60", "Semi-Urban_100"
    // ================================================================
    static final int[] POPULATIONS = {20, 50, 100};
    static final int[] DEMAND_20 = {0,3,4,3,3,1,3,5,5,19,3,6,16,6,8,4,12,3,9,5,5};
    static final int[] DEMAND_40 = {0,3,4,3,3,1,3,5,5,19,3,6,16,6,8,4,12,3,9,5,5,6,4,4,2,2,3,2,4,2,4,1,5,4,12,5,4,4,3,6,3};
    static final int[] DEMAND_60 = {0,4,4,2,8,5,5,4,1,5,3,20,1,2,3,8,3,1,5,11,1,6,5,3,5,4,5,6,10,3,15,4,6,6,6,3,5,1,6,5,1,6,11,18,4,3,1,10,10,7,6,2,6,6,2,2,2,6,6,3,2};
    static final int[] DEMAND_100 = {0,3,4,3,3,1,3,5,5,19,3,6,16,6,8,4,12,3,9,5,5,6,4,4,2,2,3,2,4,2,4,1,5,4,12,5,4,4,3,6,3,4,4,2,8,5,5,4,1,5,3,20,1,2,3,8,3,1,5,11,1,6,5,3,5,4,5,6,10,3,15,4,6,6,6,3,5,1,6,5,1,6,11,18,4,3,1,10,10,7,6,2,6,6,2,2,2,6,6,3,2};
    static final int[] DEMAND = chooseDemand(DATASET);
    static final int N = DEMAND.length - 1, POINTS = N + 1;

    static int[] chooseDemand(String dataset) {
        return switch (dataset) {
            case "Semi-Urban_20" -> DEMAND_20;
            case "Semi-Urban_40" -> DEMAND_40;
            case "Semi-Urban_60" -> DEMAND_60;
            case "Semi-Urban_100" -> DEMAND_100;
            default -> throw new IllegalArgumentException("Dataset tidak dikenal: " + dataset);
        };
    }
    static final double VAN_KMH = 40.0, DRONE_KMH = 60.0;
    static final double VAN_CAPACITY = 705.0, DRONE_CAPACITY = 6.0;
    static final double VAN_SERVICE = 300.0, DRONE_SERVICE = 30.0;
    static final double PREPARATION = 300.0, LAUNCH = 20.0, LANDING = 33.33;
    static final double EPS = 1e-9;
    static double[][] VAN;
    static double[][] DRONE;

    static double battery = 1080.0;
    static int maxIterations = 100, runs = 10;
    static String outputSuffix = "_" + N;

    public static void main(String[] args) throws Exception {
        for (int i=0; i<args.length; i++) {
            switch (args[i]) {
                case "--pilot" -> { maxIterations = 5; runs = 1; outputSuffix = "_" + N + "_pilot"; }
                case "--battery" -> {
                    if (++i >= args.length) throw new IllegalArgumentException("Nilai --battery belum diisi");
                    battery = Double.parseDouble(args[i]);
                }
                default -> throw new IllegalArgumentException("Argumen tidak dikenal: " + args[i]);
            }
        }
        if (battery != 1080.0 && battery != 1680.0)
            throw new IllegalArgumentException("Pilih --battery 1080 atau --battery 1680");
        VAN = readDistanceMatrix("Van_" + DATASET + ".csv");
        DRONE = readDistanceMatrix("Drone_" + DATASET + ".csv");
        validateData();
        int totalDemand = 0, eligible = 0;
        for (int i=1; i<=N; i++) {
            totalDemand += DEMAND[i];
            if (DEMAND[i] <= DRONE_CAPACITY) eligible++;
        }
        StringBuilder fullLog = new StringBuilder();
        String headerText = String.format(LOCALE,
                "PENGUJIAN ACO vs ABC | VDRPMDPC %s%n" +
                "=============================================================%n" +
                "Bahasa: Java | Algoritma 1: ACO | Algoritma 2: ABC%n" +
                "Permasalahan: Vehicle Routing Problem with Drones%n" +
                "Dataset: %s | Populasi: 20, 50, 100 | Iterasi maksimum: %d | Run: %d (seed 1-%d)%n" +
                "Fungsi tujuan: meminimalkan waktu pengiriman | Fitness: 1 / Objective%n" +
                "Pelanggan: %d | Matriks: %dx%d | Total demand: %d kg%n" +
                "Layak kapasitas drone: %d/%d (%.2f%%), belum tentu layak baterai%n" +
                "K=1, M=1 (sortie berurutan) | Baterai: %.0f s%n" +
                "Kecepatan van/drone: %.0f/%.0f km/jam [ASUMSI kode asal]%n" +
                "Batas evaluasi maksimum tiap run sama: populasi awal + 2 x populasi x iterasi.%n",
                DATASET, DATASET, maxIterations, runs, runs,
                N, POINTS, POINTS, totalDemand, eligible, N, 100.0*eligible/N,
                battery, VAN_KMH, DRONE_KMH);
        fullLog.append(headerText);
        System.out.print(headerText);
        if (maxIterations != 100 || runs != 10) {
            fullLog.append("MODE PILOT: bukan hasil pengujian utama!\n");
            System.out.println("MODE PILOT: bukan hasil pengujian utama!");
        }

        ArrayList<RunRecord> records = new ArrayList<>();
        for (int population : POPULATIONS) {
            double[][] objectiveSums = new double[2][maxIterations];
            double[][] fitnessSums = new double[2][maxIterations];
            double[][] timeSums = new double[2][maxIterations];
            for (int seed=1; seed<=runs; seed++) {
                // Common-random-start: kedua algoritma menerima populasi awal yang identik.
                Candidate[] commonInitial = createInitialPopulation(population, seed + population * 1000);
                double initialBest=Double.POSITIVE_INFINITY;
                for(Candidate c:commonInitial)initialBest=Math.min(initialBest,evaluate(c).objective);
                String initialLine=String.format(LOCALE,
                        "Populasi %d | Objective awal bersama ACO = ABC: %.2f detik%n",
                        population, initialBest);
                System.out.print(initialLine);
                fullLog.append(initialLine);
                for (String algorithm : new String[]{"ACO", "ABC"}) {
                    Search search = algorithm.equals("ACO")
                            ? new ACO(population, maxIterations, seed, commonInitial)
                            : new ABC(population, maxIterations, seed, commonInitial);
                    long start = System.nanoTime();
                    Candidate best = search.optimize();
                    double elapsed = (System.nanoTime()-start) / 1_000_000_000.0;
                    Eval result = best.evaluation;
                    if (!result.feasible || !Double.isFinite(result.objective) || result.objective <= 0)
                        throw new IllegalStateException("Tidak ada solusi feasible: " + algorithm);
                    records.add(new RunRecord(algorithm, population, seed, result.objective,
                            1.0 / result.objective, elapsed, search.evaluations(), result));
                    double[] history = search.history();
                    double[] times = search.timeHistory();
                    int algorithmIndex = algorithm.equals("ACO") ? 0 : 1;
                    for (int iteration=0; iteration<history.length; iteration++) {
                        objectiveSums[algorithmIndex][iteration] += history[iteration];
                        fitnessSums[algorithmIndex][iteration] += 1.0/history[iteration];
                        timeSums[algorithmIndex][iteration] += times[iteration];

                    }
                }
                RunRecord runA=records.get(records.size()-2);
                RunRecord runB=records.get(records.size()-1);
                String runLine=String.format(LOCALE,
                        "Run %d | ACO: %.2f s (%d eval.) | ABC: %.2f s (%d eval.)%n",
                        seed, runA.objective(), runA.evaluations(), runB.objective(), runB.evaluations());
                System.out.print(runLine);
                fullLog.append(runLine);
            }
            String iterationTable = formatIterationTable(population, objectiveSums, fitnessSums, timeSums);
            System.out.print(iterationTable);
            fullLog.append(iterationTable);
        }
        writeSummary(records);
        writeBestConfiguration(records);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
            printSummary(records, capture);
            printBestRoutes(records, capture);
            printWinnerSummary(records, capture);
        }
        String summaryText = buffer.toString(StandardCharsets.UTF_8);
        System.out.print(summaryText);
        fullLog.append(summaryText);
        String footer = String.format(LOCALE,
                "%nCSV disimpan di folder proyek: rekap%s.csv, tabel2_terbaik%s.csv%n" +
                "Laporan TXT: PENGUJIAN ACO vs ABC%s.txt%n" +
                "Catatan: waktu komputasi bergantung pada spesifikasi komputer dan beban sistem.%n",
                outputSuffix, outputSuffix, outputSuffix);
        fullLog.append(footer);
        System.out.print(footer);
        Path logPath = outputPath("PENGUJIAN ACO vs ABC" + outputSuffix + ".txt");
        Files.writeString(logPath, fullLog.toString(), StandardCharsets.UTF_8);
    }

    static double[][] readDistanceMatrix(String fileName) throws IOException {
        Path path = Path.of(fileName);
        if (!Files.exists(path)) {
            Path dataFolder = Path.of("Data", fileName);
            if (Files.exists(dataFolder)) path = dataFolder;
        }
        if (!Files.exists(path)) {
            throw new FileNotFoundException("Dataset tidak ditemukan: " + fileName
                    + "\nLetakkan file CSV satu folder dengan VDRPMDPC.java atau dalam folder Data/.");
        }
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        if (lines.size() < POINTS + 2) {
            throw new IOException("Format CSV tidak sesuai (harus ada 2 baris header dan " + POINTS + " baris data): " + fileName);
        }
        double[][] matrix = new double[POINTS][POINTS];
        for (int i = 0; i < POINTS; i++) {
            String[] fields = lines.get(i + 2).split(";", -1);
            if (fields.length < POINTS + 2) {
                throw new IOException("Jumlah kolom tidak sesuai pada " + fileName + ", baris " + (i + 3));
            }
            for (int j = 0; j < POINTS; j++) {
                String value = fields[j + 2].trim().replace(",", ".");
                try {
                    matrix[i][j] = Double.parseDouble(value);
                } catch (NumberFormatException ex) {
                    throw new IOException("Nilai jarak bukan angka pada " + fileName
                            + ", baris " + (i + 3) + ", kolom " + (j + 3) + ": " + value, ex);
                }
            }
        }
        return matrix;
    }

    static void validateData() {
        if (DEMAND.length != POINTS || VAN.length != POINTS || DRONE.length != POINTS)
            throw new IllegalStateException("Jumlah baris/demand dataset tidak sesuai " + POINTS + " titik");
        int total=0;
        for (int i=0; i<POINTS; i++) {
            if (VAN[i].length != POINTS || DRONE[i].length != POINTS)
                throw new IllegalStateException("Matriks tidak " + POINTS + "x" + POINTS + ", baris " + i);
            if (DEMAND[i] < 0) throw new IllegalStateException("Demand negatif");
            total += DEMAND[i];
            for (int j=0; j<POINTS; j++)
                if (!Double.isFinite(VAN[i][j]) || VAN[i][j]<0 ||
                    !Double.isFinite(DRONE[i][j]) || DRONE[i][j]<0)
                    throw new IllegalStateException("Jarak tidak valid: " + i + "," + j);
        }
        if (total > VAN_CAPACITY)
            throw new IllegalStateException("Total muatan yang dibawa van dari depot > kapasitas van");
    }

    static class Sortie {
        final int launch, customer, recovery, launchIndex, recoveryIndex;
        final double duration;
        Sortie(int l, int c, int r, int li, int ri, double duration) {
            launch=l; customer=c; recovery=r; launchIndex=li; recoveryIndex=ri; this.duration=duration;
        }
        public String toString() { return launch+" -> "+customer+" -> "+recovery; }
    }
    static class Eval {
        final boolean feasible;
        final double objective;
        final List<Integer> vanRoute;
        final List<Sortie> sorties;
        Eval(boolean ok, double time, List<Integer> route, List<Sortie> missions) {
            feasible=ok; objective=time; vanRoute=route; sorties=missions;
        }
    }
    static class Candidate {
        final int[] order;            // permutasi semua pelanggan, 1..N
        final boolean[] drone;        // pilihan penugasan drone per pelanggan
        final byte[] anchor;          // variasi anchor 0,1,2
        Eval evaluation;
        Candidate(int[] o, boolean[] d, byte[] a) {order=o;drone=d;anchor=a;}
        Candidate copy() {
            Candidate c = new Candidate(order.clone(), drone.clone(), anchor.clone());
            c.evaluation=evaluation;
            return c;
        }
        double objective() {return evaluation.objective;}
    }
    static double missionDuration(int launch, int customer, int recovery) {
        return PREPARATION + LAUNCH + DRONE_SERVICE + LANDING
                + DRONE[launch][customer] * 3600.0/DRONE_KMH
                + DRONE[customer][recovery] * 3600.0/DRONE_KMH;
    }
    // Decode genotype menjadi satu rute van dan sortie drone yang tidak tumpang tindih.
    // Jika pilihan drone tidak valid, pelanggan itu tetap dilayani van.
    static Eval evaluate(Candidate candidate) {
        boolean[] chosen = candidate.drone.clone();
        for (int c=1;c<=N;c++) if (DEMAND[c] > DRONE_CAPACITY) chosen[c]=false;
        for (int repeat=0;repeat<=N;repeat++) {
            ArrayList<Integer> route = new ArrayList<>();
            route.add(0);
            for (int c : candidate.order) if (!chosen[c]) route.add(c);
            route.add(0);
            int[] vanIndex = new int[POINTS];
            Arrays.fill(vanIndex, -1);
            for (int i=1;i<route.size()-1;i++) vanIndex[route.get(i)]=i;
            ArrayList<Sortie> missions = new ArrayList<>();
            int previousRecoveryIndex = -1;
            int rejectCustomer=-1;
            for (int p=0;p<N;p++) {
                int c=candidate.order[p];
                if (!chosen[c]) continue;
                int left=-1, right=-1;
                for (int k=p-1;k>=0;k--) if (!chosen[candidate.order[k]]) {left=candidate.order[k];break;}
                for (int k=p+1;k<N;k++) if (!chosen[candidate.order[k]]) {right=candidate.order[k];break;}
                if (left<0 || right<0) {rejectCustomer=c;break;}
                int li=vanIndex[left], ri=vanIndex[right];
                int mode=Byte.toUnsignedInt(candidate.anchor[c])%3;
                if (mode==1 && li>1) li--;
                if (mode==2 && ri<route.size()-2) ri++;
                left=route.get(li);right=route.get(ri);
                double duration=missionDuration(left,c,right);
                if (li<1 || ri>=route.size()-1 || li>=ri ||
                    li<previousRecoveryIndex || duration>battery+EPS) {
                    rejectCustomer=c;break;
                }
                missions.add(new Sortie(left,c,right,li,ri,duration));
                previousRecoveryIndex=ri;
            }
            if (rejectCustomer>=0) {chosen[rejectCustomer]=false;continue;}
            // Semua pelanggan dilayani tepat sekali, dan muatan total <= kapasitas van.
            boolean[] served=new boolean[POINTS];
            int load=0;
            for (int i=1;i<route.size()-1;i++) {
                int c=route.get(i);if (served[c])return invalid();
                served[c]=true;
            }
            for (Sortie s:missions) {
                if (served[s.customer])return invalid();
                served[s.customer]=true;
            }
            for (int c=1;c<=N;c++) {if(!served[c])return invalid();load+=DEMAND[c];}
            if(load>VAN_CAPACITY)return invalid();
            // Simulasi jadwal van dan drone; satu drone boleh sortie berulang,
            // tetapi tidak boleh berada di dua penerbangan sekaligus.
            Sortie active=null;
            double droneReady=Double.NaN, departure=0.0;
            int previous=0;
            for (int idx=1;idx<route.size();idx++) {
                int node=route.get(idx);
                double arrival=departure+VAN[previous][node]*3600.0/VAN_KMH;
                double ready=arrival+(node==0?0.0:VAN_SERVICE);
                if (active!=null && active.recoveryIndex==idx) {
                    ready=Math.max(ready,droneReady);
                    active=null;
                }
                for (Sortie s:missions) if(s.launchIndex==idx) {
                    if(active!=null)return invalid();
                    // Preparation dimulai setelah van tiba dan drone sebelumnya kembali.
                    double droneDeparture=arrival+PREPARATION+LAUNCH;
                    ready=Math.max(ready,droneDeparture);
                    droneReady=droneDeparture+
                            DRONE[s.launch][s.customer]*3600.0/DRONE_KMH+
                            DRONE_SERVICE+
                            DRONE[s.customer][s.recovery]*3600.0/DRONE_KMH+LANDING;
                    active=s;
                }
                departure=ready;
                previous=node;
            }
            if (active!=null || !Double.isFinite(departure) || departure<=0)return invalid();
            return new Eval(true,departure,route,missions);
        }
        return invalid();
    }
    static Eval invalid() {return new Eval(false,Double.POSITIVE_INFINITY,List.of(),List.of());}
    static Candidate randomCandidate(Random rng) {
        int[] order=new int[N];for(int i=0;i<N;i++)order[i]=i+1;
        for(int i=N-1;i>0;i--)swap(order,i,rng.nextInt(i+1));
        boolean[] d=new boolean[POINTS];byte[] anchor=new byte[POINTS];
        for(int c=1;c<=N;c++) {
            d[c]=DEMAND[c]<=DRONE_CAPACITY && rng.nextDouble()<0.28;
            anchor[c]=(byte)rng.nextInt(3);
        }
        return new Candidate(order,d,anchor);
    }
    static void swap(int[] a,int i,int j){int t=a[i];a[i]=a[j];a[j]=t;}

    static Candidate[] createInitialPopulation(int population, int seed) {
        Random initRng = new Random(seed);
        Candidate[] initial = new Candidate[population];
        // Satu rute nearest-neighbor, sisanya randomized nearest-neighbor.
        // Semua kandidat dibentuk sebelum pencarian, lalu disalin ke kedua algoritma.
        for (int i = 0; i < population; i++) {
            Candidate c = randomCandidate(initRng);
            boolean[] used = new boolean[POINTS];
            int current = 0;
            for (int k = 0; k < N; k++) {
                final int from = current;
                Integer[] choices = new Integer[N-k];
                int n = 0;
                for (int customer=1; customer<=N; customer++)
                    if (!used[customer]) choices[n++] = customer;
                Arrays.sort(choices, Comparator.comparingDouble(customer -> VAN[from][customer]));
                int selected = i==0 ? 0 : initRng.nextInt(Math.min(3, n));
                current = choices[selected];
                c.order[k] = current;
                used[current] = true;
            }
            initial[i] = c;
        }
        return initial;
    }

    interface Search {
        Candidate optimize();
        long evaluations();
        double[] history();
        double[] timeHistory();
    }
    static abstract class SearchBase implements Search {
        final int population, iterations;
        final Random rng;
        long count=0;
        final double[] trace;
        final double[] timeTrace;
        final Candidate[] initialPopulation;
        SearchBase(int p,int it,int seed,Candidate[] initial) {
            population=p;iterations=it;rng=new Random(seed);trace=new double[it];timeTrace=new double[it];
            if (initial == null || initial.length != p) throw new IllegalArgumentException("Populasi awal bersama tidak sesuai");
            initialPopulation = new Candidate[p];
            for (int i=0;i<p;i++) initialPopulation[i]=initial[i].copy();
        }
        Candidate score(Candidate c) {c.evaluation=evaluate(c);count++;return c;}
        // Batas evaluasi objektif yang sama untuk ACO dan ABC.
        final long evaluationBudget() { return population * (1L + 2L * iterations); }
        final boolean hasBudget() { return count < evaluationBudget(); }
        public long evaluations(){return count;}
        public double[] history(){return trace.clone();}
        public double[] timeHistory(){return timeTrace.clone();}

    }
    static class ACO extends SearchBase {
        static final double BETA=2.3, Q0=0.9, RHO=0.1;
        static final int CANDIDATE_LIST=5;
        final double[][] tau=new double[POINTS][POINTS];
        double tau0;
        int[][] nearest;
        double[][] heuristic;
        ACO(int p,int it,int seed,Candidate[] initial){super(p,it,seed,initial);}
        // Tahap proses ACO (Ant Colony Optimization):
        // 1. Membuat solusi awal dan menginisialisasi nilai feromon.
        // 2. Semut membangun urutan kunjungan berdasarkan feromon dan jarak.
        // 4. Memperbarui feromon berdasarkan solusi semut dan solusi terbaik.
        // 5. Menyimpan objective terbaik pada setiap iterasi.
        public Candidate optimize(){
            long searchStart = System.nanoTime();

            nearest=new int[POINTS][N];
            heuristic=new double[POINTS][POINTS];
            for(int from=0;from<POINTS;from++){
                final int origin=from;
                Integer[] customers=new Integer[N];
                for(int k=0;k<N;k++)customers[k]=k+1;
                Arrays.sort(customers,Comparator.comparingDouble(c->VAN[origin][c]));
                for(int k=0;k<N;k++)nearest[from][k]=customers[k];
                for(int to=1;to<POINTS;to++)
                    heuristic[from][to]=Math.pow(1.0/Math.max(VAN[from][to],1e-6),BETA);
            }
            Candidate best=null;
            // Evaluasi seluruh populasi awal bersama yang juga dipakai ABC.
            for (Candidate seedCandidate : initialPopulation) {
                Candidate c=score(seedCandidate.copy());
                if (best==null || c.objective()+EPS<best.objective()) best=c.copy();

            }
            tau0=1.0/best.objective();
            for(double[] row:tau)Arrays.fill(row,tau0);
            for(int iter=0;iter<iterations;iter++){
                // Dua batch semut per iterasi agar batas evaluasi setara dengan ABC.
                for(int ant=0;ant<2*population && hasBudget();ant++){
                    Candidate c=score(construct());
                    if(c.objective()+EPS<best.objective())best=c.copy();
                    localUpdate(c.evaluation.vanRoute);
                }
                // Pembaruan feromon global dan elitist best-so-far.
                for(int i=0;i<POINTS;i++)for(int j=0;j<POINTS;j++)tau[i][j]*=(1-RHO);
                List<Integer> route=best.evaluation.vanRoute;
                for(int i=1;i<route.size();i++)
                    tau[route.get(i-1)][route.get(i)]+=RHO/best.objective();
                trace[iter]=best.objective();
                timeTrace[iter]=(System.nanoTime()-searchStart)/1_000_000_000.0;
            }
            return best;
        }
        Candidate construct(){
            int[] order=new int[N];boolean[] used=new boolean[POINTS];
            int current=0;
            for(int k=0;k<N;k++){
                int candidateLimit=Math.min(N,CANDIDATE_LIST);
                int[] choices=new int[candidateLimit];
                int take=0;
                for(int c:nearest[current])if(!used[c]){
                    choices[take++]=c;
                    if(take==candidateLimit)break;
                }
                int chosen;
                if(rng.nextDouble()<Q0){
                    double bestWeight=-1;chosen=choices[0];
                    for(int i=0;i<take;i++){
                        int c=choices[i];double w=weight(current,c);
                        if(w>bestWeight){bestWeight=w;chosen=c;}
                    }
                }else{
                    double total=0;for(int i=0;i<take;i++)total+=weight(current,choices[i]);
                    double pick=rng.nextDouble()*total;chosen=choices[take-1];
                    for(int i=0;i<take;i++){
                        int c=choices[i];pick-=weight(current,c);
                        if(pick<=0){chosen=c;break;}
                    }
                }
                order[k]=chosen;used[chosen]=true;current=chosen;
            }
            boolean[] drone=new boolean[POINTS];byte[] anchor=new byte[POINTS];
            for(int c=1;c<=N;c++){
                drone[c]=DEMAND[c]<=DRONE_CAPACITY && rng.nextDouble()<0.28;
                anchor[c]=(byte)rng.nextInt(3);
            }
            return new Candidate(order,drone,anchor);
        }
        double weight(int from,int to){return Math.max(tau[from][to],1e-14)*heuristic[from][to];}
        void localUpdate(List<Integer> route){
            for(int i=1;i<route.size();i++){
                int a=route.get(i-1),b=route.get(i);
                tau[a][b]=(1-RHO)*tau[a][b]+RHO*tau0;
            }
        }
    }
    static class ABC extends SearchBase {
        static final int LIMIT=100;
        ABC(int p,int it,int seed,Candidate[] initial){super(p,it,seed,initial);}
        // Tahap proses ABC (Artificial Bee Colony):
        // 1. Membuat populasi awal; setiap sumber makanan mewakili satu solusi.
        // 2. Employed bees mencoba memperbaiki solusi pada sumber masing-masing.
        // 3. Onlooker bees memilih sumber berdasarkan kualitas, lalu mencoba
        //    memperbaiki solusi yang dipilih.
        // 4. Scout bees mengganti sumber makanan yang terlalu lama stagnan.
        // 5. Menyimpan solusi terbaik pada setiap iterasi.
        public Candidate optimize(){
            long searchStart = System.nanoTime();
            Candidate[] sources=new Candidate[population];int[] failures=new int[population];
            Candidate best=null;
            for(int i=0;i<population;i++){
                sources[i]=score(initialPopulation[i].copy());
                if(best==null || sources[i].objective()<best.objective())best=sources[i].copy();
            }
            for(int iter=0;iter<iterations;iter++){
                // Employed bees: satu lebah per food source.
                for(int i=0;i<population && hasBudget();i++){
                    Candidate neighbor=score(mutate(sources[i]));
                    if(neighbor.objective()+EPS<sources[i].objective()){
                        sources[i]=neighbor;failures[i]=0;
                    }else failures[i]++;
                    if(sources[i].objective()+EPS<best.objective())best=sources[i].copy();
                }
                // Onlooker bees: N onlooker untuk N food source.
                double[] probabilities=new double[population];double sum=0;
                for(int i=0;i<population;i++){
                    probabilities[i]=1.0/Math.max(sources[i].objective(),EPS);
                    sum+=probabilities[i];
                }
                for(int bee=0;bee<population && hasBudget();bee++){
                    double r=rng.nextDouble()*sum;int index=population-1;
                    for(int i=0;i<population;i++)if((r-=probabilities[i])<=0){index=i;break;}
                    Candidate neighbor=score(mutate(sources[index]));
                    if(neighbor.objective()+EPS<sources[index].objective()){
                        sources[index]=neighbor;failures[index]=0;
                    }else failures[index]++;
                    if(sources[index].objective()+EPS<best.objective())best=sources[index].copy();
                }
                // Scout bee: sumber yang stagnan selama >=100 kegagalan.
                for(int i=0;i<population && hasBudget();i++)if(failures[i]>=LIMIT){
                    sources[i]=score(randomCandidate(rng));failures[i]=0;
                    if(sources[i].objective()+EPS<best.objective())best=sources[i].copy();
                }
                trace[iter]=best.objective();
                timeTrace[iter]=(System.nanoTime()-searchStart)/1_000_000_000.0;
            }
            return best;
        }
        Candidate mutate(Candidate parent){
            Candidate c=parent.copy();
            int i=rng.nextInt(N),j=rng.nextInt(N);
            while(j==i)j=rng.nextInt(N);
            switch(rng.nextInt(5)){
                case 0 -> swap(c.order,i,j); // swap
                case 1 -> { // insertion
                    int v=c.order[i];
                    if(i<j)System.arraycopy(c.order,i+1,c.order,i,j-i);
                    else System.arraycopy(c.order,j,c.order,j+1,i-j);
                    c.order[j]=v;
                }
                case 2 -> { // reverse
                    if(i>j){int t=i;i=j;j=t;}
                    while(i<j)swap(c.order,i++,j--);
                }
                case 3 -> { // drone assignment
                    int customer=c.order[i];
                    if(DEMAND[customer]<=DRONE_CAPACITY)c.drone[customer]=!c.drone[customer];
                    else swap(c.order,i,j);
                }
                case 4 -> { // drone anchor
                    int customer=c.order[i];
                    c.anchor[customer]=(byte)((Byte.toUnsignedInt(c.anchor[customer])+1+rng.nextInt(2))%3);
                    if(!c.drone[customer] && DEMAND[customer]<=DRONE_CAPACITY)
                        c.drone[customer]=true;
                }
            }
            return c;
        }
    }

    record RunRecord(String algorithm,int population,int seed,double objective,
                     double fitness,double seconds,long evaluations,Eval best) {}
    static Path outputPath(String fileName) throws IOException { return Path.of(fileName); }

    // Setiap run menyimpan best-so-far: objective akhir adalah minimum
    // seluruh iterasi pada populasi tersebut.
    static RunRecord bestRecord(List<RunRecord> records, String algorithm) {
        RunRecord best=null;
        for(RunRecord r:records)
            if(r.algorithm().equals(algorithm) && (best==null || r.objective()<best.objective()))
                best=r;
        return Objects.requireNonNull(best);
    }
    static String winner(RunRecord a, RunRecord b) {
        return Math.abs(a.objective()-b.objective())<1e-8 ? "SETARA" :
                a.objective()<b.objective() ? "ACO" : "ABC";
    }
    static List<RunRecord> selectRecords(List<RunRecord> records, String algorithm, int population) {
        ArrayList<RunRecord> selected = new ArrayList<>();
        for (RunRecord r : records)
            if (r.algorithm().equals(algorithm) && r.population()==population) selected.add(r);
        return selected;
    }
    static double mean(List<RunRecord> rows) {
        double sum=0; for(RunRecord r:rows) sum+=r.objective();
        return sum/rows.size();
    }
    static double standardDeviation(List<RunRecord> rows) {
        if(rows.size()<2)return 0;
        double avg=mean(rows),sum=0;
        for(RunRecord r:rows) sum+=Math.pow(r.objective()-avg,2);
        return Math.sqrt(sum/(rows.size()-1)); // sample standard deviation
    }
    static double pairedTStatistic(List<RunRecord> a, List<RunRecord> b) {
        if(a.size()!=b.size() || a.size()<2) return Double.NaN;
        double[] differences=new double[a.size()];
        double avg=0;
        for(int i=0;i<a.size();i++) {
            differences[i]=a.get(i).objective()-b.get(i).objective();
            avg+=differences[i];
        }
        avg/=differences.length;
        double variance=0;
        for(double d:differences) variance+=Math.pow(d-avg,2);
        double sd=Math.sqrt(variance/(differences.length-1));
        if(sd==0) return avg==0?0:Math.copySign(Double.POSITIVE_INFINITY,avg);
        return avg/(sd/Math.sqrt(differences.length));
    }
    static double bestObjective(List<RunRecord> rows) {
        double best=Double.POSITIVE_INFINITY;
        for(RunRecord r:rows) best=Math.min(best,r.objective());
        return best;
    }
    static void writeSummary(List<RunRecord> records) throws IOException {
        ArrayList<String> lines=new ArrayList<>();
        lines.add("dataset,populasi,algoritma,jumlah_run,rata_rata_detik,sd_sampel_detik,terbaik_detik,rata_evaluasi");
        for(int pop:POPULATIONS) for(String alg:new String[]{"ACO","ABC"}) {
            List<RunRecord> rows=selectRecords(records,alg,pop);
            double eval=0;for(RunRecord r:rows)eval+=r.evaluations();
            lines.add(String.format(LOCALE,"%s,%d,%s,%d,%.8f,%.8f,%.8f,%.2f",
                    DATASET,pop,alg,rows.size(),mean(rows),standardDeviation(rows),
                    bestObjective(rows),eval/rows.size()));
        }
        Files.write(outputPath("rekap"+outputSuffix+".csv"),lines,StandardCharsets.UTF_8);
    }
    static void writeBestConfiguration(List<RunRecord> records) throws IOException {
        double bestA=Double.POSITIVE_INFINITY,bestB=Double.POSITIVE_INFINITY;
        int popA=0,popB=0;
        for(int pop:POPULATIONS) {
            double ma=mean(selectRecords(records,"ACO",pop));
            double mb=mean(selectRecords(records,"ABC",pop));
            if(ma<bestA){bestA=ma;popA=pop;}
            if(mb<bestB){bestB=mb;popB=pop;}
        }
        String win=bestA<bestB?"ACO":bestB<bestA?"ABC":"SETARA";
        Files.write(outputPath("tabel2_terbaik"+outputSuffix+".csv"),List.of(
                "dataset,populasi_terbaik_aco,rata_rata_aco,populasi_terbaik_abc,rata_rata_abc,algoritma_unggul",
                String.format(LOCALE,"%s,%d,%.8f,%d,%.8f,%s",DATASET,popA,bestA,popB,bestB,win)),
                StandardCharsets.UTF_8);
    }
    static String formatIterationTable(int population, double[][] objectives,
                                       double[][] fitnesses, double[][] times) {
        StringBuilder table = new StringBuilder();
        table.append(String.format(LOCALE,"%nPOPULASI %d: PROSES ITERASI%n",
                population,runs));
        table.append("Objective = solusi terbaik sampai iterasi tersebut; fitness = 1/objective.\n");
        table.append("Waktu komputasi = durasi tiap iterasi (detik); baris pertama termasuk inisialisasi.\n");
        table.append("Iterasi |       Objective (detik)       |             Fitness             |    Durasi Iterasi (detik)\n");
        table.append("        |      ACO      |      ABC      |      ACO       |      ABC       |      ACO      |      ABC\n");
        table.append("--------+---------------+---------------+----------------+----------------+---------------+--------------\n");
        for(int i=0;i<maxIterations;i++)
            table.append(String.format(LOCALE,"%7d | %13.2f | %13.2f | %.12f | %.12f | %13.6f | %12.6f%n",
                    i+1,objectives[0][i]/runs,objectives[1][i]/runs,
                    fitnesses[0][i]/runs,fitnesses[1][i]/runs,
                    (times[0][i]-(i==0?0:times[0][i-1]))/runs,
                    (times[1][i]-(i==0?0:times[1][i-1]))/runs));
        return table.toString();
    }

    static void printSummary(List<RunRecord> records, PrintStream out){
        out.println("\n================ RINGKASAN 10 RUN ================");
        out.println("Pop | Alg | Rata-rata (s) | SD (s) | Terbaik (s) | Rata-rata evaluasi");
        for(int pop:POPULATIONS) for(String alg:new String[]{"ACO","ABC"}) {
            List<RunRecord> rows=selectRecords(records,alg,pop);
            double eval=0;for(RunRecord r:rows)eval+=r.evaluations();
            out.printf(LOCALE,"%3d | %3s | %13.2f | %6.2f | %11.2f | %10.1f%n",
                    pop,alg,mean(rows),standardDeviation(rows),bestObjective(rows),eval/rows.size());
        }
        out.println("\nPersentase perbedaan rata-rata (positif = ACO lebih baik):");
        for(int pop:POPULATIONS) {
            double a=mean(selectRecords(records,"ACO",pop));
            double b=mean(selectRecords(records,"ABC",pop));
            double diff=(b-a)/b*100.0;
            out.printf(LOCALE,"Populasi %d: %.2f%%%n",pop,diff);
            List<RunRecord> rowsA=selectRecords(records,"ACO",pop);
            List<RunRecord> rowsB=selectRecords(records,"ABC",pop);
            if(rowsA.size()>=2) {
                double t=pairedTStatistic(rowsA,rowsB);
                out.printf(LOCALE,"  Uji t berpasangan: t = %.3f | %s (alpha 0,05; df=%d)%n",
                        t,Math.abs(t)>2.262?"berbeda signifikan":"belum signifikan",rowsA.size()-1);
            }
        }
        out.println("SD menggunakan standar deviasi sampel (n-1). Objective lebih kecil lebih baik.");
        out.println("Batas evaluasi maksimum per run sama: populasi + 2 x populasi x iterasi.");
    }
    static void printBestRoutes(List<RunRecord> records, PrintStream out){
        for(String alg:new String[]{"ACO","ABC"}){
            RunRecord best=null;
            for(RunRecord r:records)if(r.algorithm().equals(alg) && (best==null||r.objective()<best.objective()))best=r;
            out.printf(LOCALE,"\nRUTE TERBAIK %s (seluruh konfigurasi): pop=%d obj=%.2f detik%n",
                    alg,best.population(),best.objective());
            out.println("Van: "+best.best().vanRoute);
            if(best.best().sorties.isEmpty())out.println("Drone: tidak digunakan pada solusi terbaik ini");
            else for(Sortie s:best.best().sorties)
                out.printf(LOCALE,"Drone: %s | durasi operasi %.2f s%n",s,s.duration);
        }
    }
    static void printWinnerSummary(List<RunRecord> records, PrintStream out){
        double bestA=Double.POSITIVE_INFINITY,bestB=Double.POSITIVE_INFINITY;
        int popA=0,popB=0;
        for(int pop:POPULATIONS) {
            double ma=mean(selectRecords(records,"ACO",pop));
            double mb=mean(selectRecords(records,"ABC",pop));
            if(ma<bestA){bestA=ma;popA=pop;}
            if(mb<bestB){bestB=mb;popB=pop;}
        }
        String result=bestA<bestB?"ACO":bestB<bestA?"ABC":"SETARA";
        out.println("\n================ KESIMPULAN SINGKAT ================");
        out.printf(LOCALE,"ACO: rata-rata terbaik %.2f s (populasi %d)%n",bestA,popA);
        out.printf(LOCALE,"ABC: rata-rata terbaik %.2f s (populasi %d)%n",bestB,popB);
        out.println("Kesimpulan berdasarkan rata-rata 10 run: "+result);
    }
}