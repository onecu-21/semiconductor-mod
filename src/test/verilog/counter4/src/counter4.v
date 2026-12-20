module counter4(input clk, output reg [3:0] out = 0);
    always @(posedge clk) out <= out + 4'd1;
endmodule
